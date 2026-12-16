package com.lokalapps.sdk.calling.internal.audio

import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import com.lokalapps.sdk.core.app.HostApp
import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.awaitCancellation

internal actual val platformAudioLog: AudioLog get() = AndroidAudioLog

/**
 * Logs the sounds playing, by usage (a game's is `game`, a call's `voice_call`; Android 8 and newer), the recordings,
 * with `silenced` when another app took the microphone from one (Android 10 and newer), and the audio mode. Android
 * doesn't say which app plays or records, so the call's own audio is listed too. Each logs only when it changes.
 */
private object AndroidAudioLog : AudioLog {
    override suspend fun follow(callId: String) {
        // Without Core's startup hook there's no app to ask.
        val audio = HostApp.application?.getSystemService(AudioManager::class.java) ?: return
        // Every callback comes on the main thread, so the last values need no lock.
        val main = Handler(Looper.getMainLooper())
        val last = mutableMapOf<String, String>()
        fun changed(what: String, value: String) {
            if (last.put(what, value) != value) Log.i { "Audio $what: [$value], callId=$callId" }
        }
        // Before Android 12 nothing says when the mode changes, so it's read again with each other change.
        fun modeNow() = changed("mode", modeName(audio.mode))
        val recording = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                changed("recording", recordings(configs))
                modeNow()
            }
        }
        main.post {
            modeNow()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) changed("playing", players(audio.activePlaybackConfigurations))
            changed("recording", recordings(audio.activeRecordingConfigurations))
        }
        // Each newer callback lives in its own function. This suspend function keeps only the way to stop it, so older
        // Android never has to load the callback's class when the coroutine resumes.
        val stopPlayback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            watchPlayback(audio, main) { configs -> changed("playing", players(configs)); modeNow() }
        } else null
        audio.registerAudioRecordingCallback(recording, main)
        val stopMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) watchMode(audio, main) { changed("mode", modeName(it)) } else null
        try {
            awaitCancellation()
        } finally {
            stopPlayback?.invoke()
            audio.unregisterAudioRecordingCallback(recording)
            stopMode?.invoke()
        }
    }

    /** Reports the players on each change, on [main]. Returns how to stop. */
    @RequiresApi(Build.VERSION_CODES.O)
    private fun watchPlayback(audio: AudioManager, main: Handler, changed: (List<AudioPlaybackConfiguration>) -> Unit): () -> Unit {
        val callback = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) = changed(configs)
        }
        audio.registerAudioPlaybackCallback(callback, main)
        return { audio.unregisterAudioPlaybackCallback(callback) }
    }

    /** Reports the audio mode on each change, on [main]. Returns how to stop. */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun watchMode(audio: AudioManager, main: Handler, changed: (Int) -> Unit): () -> Unit {
        val listener = AudioManager.OnModeChangedListener { changed(it) }
        audio.addOnModeChangedListener({ main.post(it) }, listener)
        return { audio.removeOnModeChangedListener(listener) }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun players(configs: List<AudioPlaybackConfiguration>): String =
        configs.map { usageName(it.audioAttributes.usage) }.sorted().joinToString().ifEmpty { "nothing" }

    private fun recordings(configs: List<AudioRecordingConfiguration>): String = configs.map {
        val silenced = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && it.isClientSilenced
        sourceName(it.clientAudioSource) + if (silenced) " silenced" else ""
    }.sorted().joinToString().ifEmpty { "nothing" }

    private fun usageName(usage: Int) = when (usage) {
        AudioAttributes.USAGE_GAME -> "game"
        AudioAttributes.USAGE_MEDIA -> "media"
        AudioAttributes.USAGE_VOICE_COMMUNICATION -> "voice_call"
        AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING -> "call_signalling"
        AudioAttributes.USAGE_NOTIFICATION_RINGTONE -> "ringtone"
        AudioAttributes.USAGE_NOTIFICATION -> "notification"
        AudioAttributes.USAGE_ALARM -> "alarm"
        AudioAttributes.USAGE_ASSISTANCE_SONIFICATION -> "sonification"
        AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE -> "navigation"
        AudioAttributes.USAGE_UNKNOWN -> "unknown"
        else -> "usage $usage"
    }

    private fun sourceName(source: Int) = when (source) {
        MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "voice_call"
        MediaRecorder.AudioSource.MIC -> "mic"
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> "voice_recognition"
        MediaRecorder.AudioSource.CAMCORDER -> "camcorder"
        MediaRecorder.AudioSource.UNPROCESSED -> "unprocessed"
        MediaRecorder.AudioSource.DEFAULT -> "default"
        else -> "source $source"
    }

    private fun modeName(mode: Int) = when (mode) {
        AudioManager.MODE_NORMAL -> "normal"
        AudioManager.MODE_RINGTONE -> "ringtone"
        AudioManager.MODE_IN_CALL -> "in_call"
        AudioManager.MODE_IN_COMMUNICATION -> "in_communication"
        else -> "mode $mode"
    }
}
