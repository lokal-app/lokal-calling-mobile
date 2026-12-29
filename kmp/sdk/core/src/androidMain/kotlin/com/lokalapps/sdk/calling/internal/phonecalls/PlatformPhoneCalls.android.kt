package com.lokalapps.sdk.calling.internal.phonecalls

import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.lokalapps.sdk.core.app.HostApp
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

internal actual val platformPhoneCalls: PhoneCalls get() = AndroidPhoneCalls

/**
 * Reads the audio mode and the recordings, which need no permission; the phone-state APIs need `READ_PHONE_STATE`.
 * It sees mobile calls, ringing or in progress, from the mode. The mode alone can't tell another app's VoIP call
 * (`MODE_IN_COMMUNICATION`) from this SDK's own, which uses that mode too and can leave it set just after one ends.
 * So another app's call is seen from the microphone instead. Apps like WhatsApp don't tell Telecom about their calls.
 */
internal object AndroidPhoneCalls : PhoneCalls {
    // Without Core's startup hook there's no app to ask; don't refuse calls for it.
    private val audio: AudioManager? get() = HostApp.application?.getSystemService(AudioManager::class.java)

    override fun active(ownAudioEnding: Boolean): Boolean {
        val audio = audio ?: return false
        // Agora stops recording only once its engine is released, a moment after the call ends.
        return otherCallActive(audio.mode, if (ownAudioEnding) 0 else audio.activeRecordingConfigurations.size)
    }

    @OptIn(FlowPreview::class)
    override fun answered(held: StateFlow<Boolean>): Flow<Boolean> {
        val audio = audio ?: return flowOf(false)
        val phone = modes(audio).map { it == AudioManager.MODE_IN_CALL }
        val microphone = MicrophoneWatch()
        // A change counts once it lasts, so a quick restart of the call's own microphone doesn't hold the call.
        val app = combine(phone, recordings(audio), held, microphone::taken).distinctUntilChanged().debounce(MICROPHONE_SETTLE_MILLIS)
        return combine(phone, app) { onPhone, onApp -> onPhone || onApp }.distinctUntilChanged()
    }

    /** The audio mode now, then on each change. Android 12 and newer say when it changes; older ones are asked once a second. */
    private fun modes(audio: AudioManager): Flow<Int> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) callbackFlow {
            val listener = AudioManager.OnModeChangedListener { trySend(it) }
            audio.addOnModeChangedListener(Runnable::run, listener)
            trySend(audio.mode)
            awaitClose { audio.removeOnModeChangedListener(listener) }
        } else flow {
            while (true) {
                emit(audio.mode)
                delay(MODE_CHECK_MILLIS)
            }
        }

    /** Whether each recording is silenced, now and on each change. Android 9 and older never say, so all are false. */
    private fun recordings(audio: AudioManager): Flow<List<Boolean>> = callbackFlow {
        fun send(configs: List<AudioRecordingConfiguration>) {
            trySend(configs.map { Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && it.isClientSilenced })
        }
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) = send(configs)
        }
        audio.registerAudioRecordingCallback(callback, Handler(Looper.getMainLooper()))
        send(audio.activeRecordingConfigurations)
        awaitClose { audio.unregisterAudioRecordingCallback(callback) }
    }

    private const val MODE_CHECK_MILLIS = 1_000L
    private const val MICROPHONE_SETTLE_MILLIS = 1_000L
}

/**
 * Whether the phone is on a call outside this SDK, from the audio mode and the number of recordings, when the SDK has
 * no call. A mobile call, ringing or in progress, sets the mode. Another app's call records, so a recording counts,
 * whatever the mode: Agora, for one, uses `MODE_NORMAL` on some phones. A recording that isn't a call, such as a
 * voice note, counts too; it holds the microphone all the same.
 */
internal fun otherCallActive(mode: Int, recordings: Int): Boolean =
    mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE ||
        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mode == AudioManager.MODE_CALL_SCREENING) ||
        recordings > 0

/**
 * Whether another app took the microphone from the SDK's call, from each recording's silenced flag. The call
 * records alone. When another app's call answers, Android silences the call's recording if that app is in front;
 * otherwise the other app's recording joins it, silenced. Android doesn't say whose recording is whose. While the
 * call is [held], its microphone is off, so any recording is the other app's.
 */
internal fun microphoneTaken(silenced: List<Boolean>, held: Boolean): Boolean =
    if (held) silenced.isNotEmpty() else silenced.size > 1 || silenced.any { it }

/**
 * [microphoneTaken] for one call of the SDK's, with one exception. When a mobile call ends, a provider may open the
 * held call's microphone again by itself, before the call resumes. Agora does. That recording is the call's own, and
 * would keep the call held for good. So once a mobile call has ended while the call is held, no recording counts
 * until the call has resumed. Another app that still has the microphone then is seen as it is for any call that
 * isn't held.
 */
internal class MicrophoneWatch {
    private var wasOnPhone = false
    private var phoneCallEndedWhileHeld = false

    /** Whether another app has the microphone. [onPhone] says a mobile call is in progress. */
    fun taken(onPhone: Boolean, silenced: List<Boolean>, held: Boolean): Boolean {
        if (!held || onPhone) phoneCallEndedWhileHeld = false
        else if (wasOnPhone) phoneCallEndedWhileHeld = true
        wasOnPhone = onPhone
        return !phoneCallEndedWhileHeld && microphoneTaken(silenced, held)
    }
}
