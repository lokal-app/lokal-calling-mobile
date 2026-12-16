package com.lokalapps.sdk.calling.demo.controller

import kotlin.math.PI
import kotlin.math.sin

/**
 * A game's own sound, to test how a call meets it: a short melody in a loop, as a game plays its music. It doesn't
 * change the phone's audio settings itself. [start] reports what happens to it, such as a failure or a restart.
 */
internal interface GameSound {
    fun start(report: (message: String, good: Boolean) -> Unit)
    fun stop()
}

/** Android: an `AudioTrack` with the game usage. iOS: an `AVAudioEngine`, which leaves the audio session alone. */
internal expect fun gameSound(): GameSound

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
