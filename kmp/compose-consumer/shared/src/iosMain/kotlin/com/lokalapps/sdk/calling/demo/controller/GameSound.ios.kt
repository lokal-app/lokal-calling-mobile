@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package com.lokalapps.sdk.calling.demo.controller

import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioEngineConfigurationChangeNotification
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVAudioPlayerNode
import platform.AVFAudio.AVAudioPlayerNodeBufferLoops
import platform.Foundation.NSError
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.darwin.NSObjectProtocol

internal actual fun gameSound(): GameSound = IosGameSound()

/**
 * Plays the melody in a loop through an `AVAudioEngine`, as games do, without changing the audio session. When the
 * session changes under it, as when a call starts, iOS stops the engine and says its configuration changed; a game
 * starts it again, and so does this. Main thread.
 */
private class IosGameSound : GameSound {
    private var engine: AVAudioEngine? = null
    private var changes: NSObjectProtocol? = null

    override fun start(report: (message: String, good: Boolean) -> Unit) {
        if (engine != null) return
        val engine = AVAudioEngine()
        val player = AVAudioPlayerNode()
        val format = AVAudioFormat(standardFormatWithSampleRate = SAMPLE_RATE.toDouble(), channels = 1u)
        val samples = gameMelody(SAMPLE_RATE)
        val buffer = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = samples.size.toUInt())
        val channel = buffer.floatChannelData?.get(0) ?: return report("Can't make the sound's buffer", false)
        samples.forEachIndexed { i, sample -> channel[i] = sample }
        buffer.frameLength = samples.size.toUInt()
        engine.attachNode(player)
        engine.connect(player, engine.mainMixerNode, format)
        this.engine = engine
        changes = NSNotificationCenter.defaultCenter.addObserverForName(AVAudioEngineConfigurationChangeNotification, engine, NSOperationQueue.mainQueue) { _ ->
            val restarted = play(engine, player, buffer)
            report(if (restarted == null) "The audio changed under it: started again" else "The audio changed under it, and it can't start again: $restarted", restarted == null)
        }
        play(engine, player, buffer)?.let { report("Can't play: $it", false) }
    }

    /** Starts [engine] and plays [buffer] in a loop. Returns why it couldn't, or null. */
    private fun play(engine: AVAudioEngine, player: AVAudioPlayerNode, buffer: AVAudioPCMBuffer): String? = memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        if (!engine.startAndReturnError(error.ptr)) return@memScoped error.value?.localizedDescription ?: "unknown error"
        // Drops what it had scheduled before a restart, so the loop isn't queued twice.
        player.stop()
        player.scheduleBuffer(buffer, null, AVAudioPlayerNodeBufferLoops, null)
        player.play()
        null
    }

    override fun stop() {
        changes?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        changes = null
        engine?.stop()
        engine = null
    }

    private companion object {
        const val SAMPLE_RATE = 44_100
    }
}
