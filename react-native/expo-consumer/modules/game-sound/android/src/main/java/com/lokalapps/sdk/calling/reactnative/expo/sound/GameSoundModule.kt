package com.lokalapps.sdk.calling.reactnative.expo.sound

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import kotlin.math.PI
import kotlin.math.sin

/**
 * Test only: a game's own sound, to test how a call meets it. It plays a short melody in a loop with the game usage,
 * as games do. It doesn't ask for audio focus. The Compose demo's GameSound.android.kt does the same.
 */
class GameSoundModule : Module() {
    private var track: AudioTrack? = null

    override fun definition() = ModuleDefinition {
        Name("GameSound")
        // iOS reports a restart with it. Android never sends it.
        Events("onReport")
        /** Starts the loop. Returns why it couldn't, or null. */
        AsyncFunction("start") { -> start() }
        AsyncFunction("stop") { -> stop() }
        OnDestroy { stop() }
    }

    @Synchronized
    private fun start(): String? {
        if (track != null) return null
        val samples = gameMelody(SAMPLE_RATE)
        return try {
            val made = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(samples.size * Float.SIZE_BYTES)
                .build()
            track = made
            made.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
            made.setLoopPoints(0, samples.size, -1)
            made.play()
            null
        } catch (e: Exception) {
            stop()
            "Can't play: $e"
        }
    }

    @Synchronized
    private fun stop() {
        // stop() throws for a track that never started, as after a failed start.
        track?.run { runCatching { stop() }; release() }
        track = null
    }

    private companion object {
        const val SAMPLE_RATE = 44_100
    }
}

/**
 * Four rising notes and a pause, 1.2 s in all, as mono samples from -1 to 1. A tune is easy to tell apart from a voice,
 * so it's easy to hear when it reaches the other phone.
 */
internal fun gameMelody(sampleRate: Int): FloatArray {
    // C5, E5, G5 and C6.
    val notes = listOf(523.25, 659.25, 783.99, 1046.5)
    val note = sampleRate * 15 / 100
    val pause = sampleRate * 60 / 100
    // Each note fades in and out over 10 ms, so it doesn't click.
    val fade = sampleRate / 100
    val samples = FloatArray(notes.size * note + pause)
    notes.forEachIndexed { n, frequency ->
        for (i in 0 until note) {
            val level = minOf(i, note - 1 - i, fade).toDouble() / fade
            samples[n * note + i] = (0.3 * level * sin(2 * PI * frequency * i / sampleRate)).toFloat()
        }
    }
    return samples
}
