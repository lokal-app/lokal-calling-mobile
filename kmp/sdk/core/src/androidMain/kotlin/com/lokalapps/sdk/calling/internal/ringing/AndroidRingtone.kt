package com.lokalapps.sdk.calling.internal.ringing

import android.annotation.SuppressLint
import android.app.Application
import android.app.NotificationManager
import android.content.ContentResolver
import android.content.ContentUris
import android.content.res.Resources
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.provider.Settings
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import com.lokalapps.sdk.calling.CallHandle
import com.lokalapps.sdk.calling.CallingOptions
import com.lokalapps.sdk.calling.LokalCallingSdk
import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * Rings for an incoming call while it rings, whether the app's screens are visible or not: the app's ringtone
 * ([CallingOptions.ringtone], else the phone's, else a stock sound), looping, and vibration. It follows the phone's ring mode and Do Not
 * Disturb ([ringStyle]). The call notification itself is silent, so the sound doesn't play twice. The user can
 * silence it ([RingSilencers]), and it stops as soon as they answer or decline ([silence]). Main thread only.
 */
internal class AndroidRingtone(private val app: Application) {
    private val scope = MainScope()
    private val audio get() = app.getSystemService(AudioManager::class.java)
    private val sound = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
    private val silencers = RingSilencers(app, ringing = { state !is State.Idle }, silence = { why -> current?.let { silence(it, why) } })

    /** The ring, if a call rings: playing, or silenced while the call still rings on screen. */
    private sealed interface State {
        data object Idle : State
        class Playing(val callId: String, val sound: Sound?, val focus: AudioFocusRequestCompat?, val vibrating: Boolean, val silencers: Job) : State
        class Silenced(val callId: String) : State
    }
    private var state: State = State.Idle
    private val current: String? get() = when (val now = state) {
        State.Idle -> null
        is State.Playing -> now.callId
        is State.Silenced -> now.callId
    }

    /** [call] rings: rings until it stops ringing. [canShow] says whether the user can see the call (a screen or the notification). */
    fun ring(call: CallHandle, canShow: () -> Boolean) {
        scope.launch {
            // ringAlert with the app never in front: true while the call rings, then false once.
            ringAlert(call.state, flowOf(false)).collect { stillRinging ->
                if (stillRinging) start(call.callId, canShow()) else stop(call.callId)
            }
        }
    }

    private fun start(callId: String, canShow: Boolean) {
        current?.let(::stop)
        // Notifications are off and no screen is open: the user can't answer, so a sound would only confuse them.
        if (!canShow) return Log.i { "Not ringing: the call can't show (notifications are off). callId=$callId" }
        val style = ringStyle(ringerMode(), doNotDisturb())
        val custom = LokalCallingSdk.options.ringtone
        val phoneRingtone = phoneRingtone()
        Log.i { "Ringing ${style.text} (ringer ${ringerMode()}, Do Not Disturb ${doNotDisturb()}), ringtone=${custom ?: "the phone's"}, phone's ringtone=$phoneRingtone, callId=$callId" }
        if (style == RingStyle.SILENT) {
            state = State.Silenced(callId)
            return
        }
        val withSound = style == RingStyle.SOUND_AND_VIBRATION
        state = State.Playing(
            callId,
            sound = if (withSound) Sound(callId, custom, phoneRingtone) else null,
            focus = if (withSound) takeFocus() else null,
            vibrating = vibrate(callId),
            // Cancelled when the ring goes quiet, which removes the receivers.
            silencers = scope.launch {
                silencers.presses()
                    .catch { e -> Log.unexpected("ring_silencer_failed", mapOf("call_id" to callId), e) { "Can't listen for the power and volume keys to silence the ring: callId=$callId" } }
                    .collect { why -> silence(callId, why) }
            },
        )
    }

    /**
     * Stops the sound and vibration of [callId]'s ring, which keeps ringing on screen: the user silenced it ([why]), or
     * answered or declined it. Returns whether anything was still playing.
     */
    fun silence(callId: String, why: String): Boolean {
        val playing = state as? State.Playing ?: return false
        if (playing.callId != callId) return false
        state = State.Silenced(callId)
        quiet(playing)
        Log.i { "Ringtone silenced by $why: callId=$callId" }
        return true
    }

    private fun stop(callId: String) {
        if (current != callId) return
        (state as? State.Playing)?.let(::quiet)
        state = State.Idle
        Log.i { "Ringing stopped: callId=$callId" }
    }

    private fun quiet(ring: State.Playing) {
        ring.sound?.stop()
        if (ring.vibrating) vibrator()?.cancel()
        ring.focus?.let { AudioManagerCompat.abandonAudioFocusRequest(audio, it) }
        ring.silencers.cancel()
    }

    /** A sound a ring can try. [uri] runs on the player's worker; null means this phone has no such sound. */
    private class RingSound(val kind: RingSoundKind, val name: String, val uri: () -> Uri?)

    /** The sounds a ring tries, in order, until one plays. */
    private fun ringSounds(custom: String?): List<RingSound> = listOfNotNull(
        custom?.let { RingSound(RingSoundKind.APP, "the app's ringtone $it") { Uri.parse(it) } },
        RingSound(RingSoundKind.PHONE, "the phone's ringtone") { Settings.System.DEFAULT_RINGTONE_URI },
        RingSound(RingSoundKind.FALLBACK, "Android's fallback ring", ::fallbackRing),
        RingSound(RingSoundKind.FALLBACK, "the phone's first stock ringtone", ::stockRingtone),
    )

    /** The ringtone the user set in the phone's settings. Null when they chose None, which some phones save as blank. */
    private fun phoneRingtone(): Uri? = RingtoneManager.getActualDefaultRingtoneUri(app, RingtoneManager.TYPE_RINGTONE)
        ?.takeUnless { it.toString().isBlank() }

    /** Android's own last-resort ring, which its `Ringtone` class plays when the ringtone can't. Every app can read it. */
    @SuppressLint("DiscouragedApi") // A framework-private resource has no public constant.
    private fun fallbackRing(): Uri? = Resources.getSystem().getIdentifier("fallbackring", "raw", "android")
        .takeIf { it != 0 }
        ?.let { Uri.parse("${ContentResolver.SCHEME_ANDROID_RESOURCE}://android/$it") }

    /** The first of the phone's built-in ringtones, by title. Built-in sounds need no storage permission. */
    private fun stockRingtone(): Uri? = app.contentResolver.query(
        MediaStore.Audio.Media.INTERNAL_CONTENT_URI,
        arrayOf(MediaStore.Audio.Media._ID),
        "${MediaStore.Audio.Media.IS_RINGTONE} != 0",
        null,
        MediaStore.Audio.Media.TITLE,
    )?.use { if (it.moveToFirst()) ContentUris.withAppendedId(MediaStore.Audio.Media.INTERNAL_CONTENT_URI, it.getLong(0)) else null }

    /**
     * Plays the first of [ringSounds] that works. Each player owns a Looper worker, so a stuck platform release cannot
     * stall the UI or a replacement player.
     */
    private inner class Sound(private val callId: String, private val custom: String?, private val phoneRingtone: Uri?) {
        private val left = ArrayDeque(ringSounds(custom))

        /** Why the phone's ringtone failed, kept for the report if no fallback plays either. */
        private var phoneError: Exception? = null
        private var player: RingtonePlayer<MediaPlayer>? = playNext()

        fun stop() {
            val previous = player
            player = null
            previous?.stop()
        }

        private fun playNext(): RingtonePlayer<MediaPlayer>? = left.removeFirstOrNull()?.let { newPlayer(it).also { player -> player.prepare() } }

        private fun newPlayer(ringSound: RingSound): RingtonePlayer<MediaPlayer> {
            val thread = HandlerThread("LokalCallingRingtone").apply { start() }
            val worker = Handler(thread.looper).asCoroutineDispatcher("LokalCallingRingtone")
            lateinit var owner: RingtonePlayer<MediaPlayer>
            owner = RingtonePlayer(scope, worker,
                create = { MediaPlayer() },
                preparePlayer = { next, prepared, failed ->
                    next.setAudioAttributes(sound)
                    next.setDataSource(app, ringSound.uri() ?: throw IllegalStateException("Not found on this phone: ${ringSound.name}"))
                    next.isLooping = true
                    next.setOnPreparedListener { prepared() }
                    next.setOnErrorListener { _, what, extra ->
                        failed(RuntimeException("MediaPlayer error what=$what extra=$extra"))
                        true
                    }
                    next.prepareAsync()
                },
                startPlayer = { it.start() },
                stopPlayer = { it.stop() },
                releasePlayer = {
                    try {
                        it.release()
                    } catch (error: RuntimeException) {
                        Log.unexpected("ringtone_failed", mapOf("call_id" to callId, "step" to "release"), error) { "Can't release the ringtone player: callId=$callId" }
                    }
                },
                closeWorker = { thread.quitSafely() },
                onFailure = { error -> scope.launch { failed(owner, ringSound, error) } },
            )
            return owner
        }

        private fun failed(owner: RingtonePlayer<MediaPlayer>, ringSound: RingSound, cause: Exception) {
            if (player !== owner) return
            if (ringSound.kind == RingSoundKind.PHONE) phoneError = cause
            val details = mapOf("call_id" to callId, "ringtone" to ringSound.name, "phone_ringtone" to phoneRingtone.toString(), "step" to "play")
            val next = left.firstOrNull()?.name
            when (afterSoundFailure(ringSound.kind, phoneRingtoneIsNone = phoneRingtone == null, appChoseRingtone = custom != null, moreLeft = next != null)) {
                AfterSoundFailure.SILENT_BY_CHOICE -> {
                    player = null
                    Log.i { "The phone's ringtone is None: ringing with vibration only. callId=$callId" }
                }
                AfterSoundFailure.REPORT_AND_TRY_NEXT -> {
                    Log.unexpected("ringtone_failed", details, cause) { "Can't play ${ringSound.name}: trying $next. callId=$callId" }
                    player = playNext()
                }
                AfterSoundFailure.TRY_NEXT -> {
                    Log.w { "Can't play ${ringSound.name}: trying $next. phone's ringtone=$phoneRingtone, callId=$callId, error=$cause" }
                    player = playNext()
                }
                AfterSoundFailure.REPORT_VIBRATION_ONLY -> {
                    player = null
                    // The phone ringtone's error says why the user's own sound failed; the last fallback's is in the message.
                    Log.unexpected("ringtone_failed", details, phoneError ?: cause) {
                        "Can't play any ringtone (the phone's is $phoneRingtone; last, ${ringSound.name}: $cause): ringing with vibration only. callId=$callId"
                    }
                }
            }
        }
    }

    /** Asks other apps' sound to pause while it rings, as the phone's own ringtone does. */
    private fun takeFocus(): AudioFocusRequestCompat {
        val request = AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributesCompat.Builder().setUsage(AudioAttributesCompat.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributesCompat.CONTENT_TYPE_SONIFICATION).build())
            // The builder needs a listener. The ring doesn't change if another app takes the focus.
            .setOnAudioFocusChangeListener {}
            .build()
        AudioManagerCompat.requestAudioFocus(audio, request)
        return request
    }

    /** Starts vibrating, and returns whether it did. */
    private fun vibrate(callId: String): Boolean {
        val vibrator = vibrator()
        if (vibrator == null || !vibrator.hasVibrator()) return false.also { Log.d { "No vibrator: callId=$callId" } }
        return try {
            // On for a second, off for a second, repeated from the start.
            val pattern = longArrayOf(0, 1_000, 1_000)
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                    vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0), VibrationAttributes.createForUsage(VibrationAttributes.USAGE_RINGTONE))
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ->
                    @Suppress("DEPRECATION") vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0), sound)
                else -> @Suppress("DEPRECATION") vibrator.vibrate(pattern, 0, sound)
            }
            true
        } catch (e: Exception) {
            Log.unexpected("ringtone_failed", mapOf("call_id" to callId, "step" to "vibrate"), e) { "Can't vibrate for the call: callId=$callId" }
            false
        }
    }

    private fun vibrator(): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) app.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else app.getSystemService(Vibrator::class.java)

    private fun ringerMode(): RingerMode = when (audio.ringerMode) {
        AudioManager.RINGER_MODE_SILENT -> RingerMode.SILENT
        AudioManager.RINGER_MODE_VIBRATE -> RingerMode.VIBRATE
        else -> RingerMode.NORMAL
    }

    private fun doNotDisturb(): Boolean =
        app.getSystemService(NotificationManager::class.java).currentInterruptionFilter.let {
            it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        }
}
