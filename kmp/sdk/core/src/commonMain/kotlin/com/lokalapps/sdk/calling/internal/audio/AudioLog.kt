package com.lokalapps.sdk.calling.internal.audio

/**
 * Logs what the phone's audio does during a call: sounds playing (the app's own, such as a game's, or another
 * app's call), recordings, and the audio mode or session. It only logs. It shows how an app's own sound and other
 * apps' calls meet a call's audio.
 */
internal fun interface AudioLog {
    /** Logs for [callId] until cancelled. */
    suspend fun follow(callId: String)
}

/** Android: playback, recordings and the audio mode. iOS: the audio session's interruptions, routes and other audio. */
internal expect val platformAudioLog: AudioLog
