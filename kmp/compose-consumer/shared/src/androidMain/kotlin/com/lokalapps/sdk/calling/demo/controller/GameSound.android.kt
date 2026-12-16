package com.lokalapps.sdk.calling.demo.controller

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

internal actual fun gameSound(): GameSound = AndroidGameSound()

/** Plays the melody in a loop with the game usage, as games do. It doesn't ask for audio focus. Main thread. */
private class AndroidGameSound : GameSound {
    private var track: AudioTrack? = null

    override fun start(report: (message: String, good: Boolean) -> Unit) {
        if (track != null) return
        val samples = gameMelody(SAMPLE_RATE)
        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(samples.size * Float.SIZE_BYTES)
                .build()
            this.track = track
            track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
            track.setLoopPoints(0, samples.size, -1)
            track.play()
        } catch (e: Exception) {
            stop()
            report("Can't play: $e", false)
        }
    }

    override fun stop() {
        // stop() throws for a track that never started, as after a failed start.
        track?.run { runCatching { stop() }; release() }
        track = null
    }

    private companion object {
        const val SAMPLE_RATE = 44_100
    }
}
