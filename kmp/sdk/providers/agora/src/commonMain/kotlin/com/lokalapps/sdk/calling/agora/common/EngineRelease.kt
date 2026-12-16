package com.lokalapps.sdk.calling.agora.common

import com.lokalapps.sdk.core.logging.Log

/**
 * Lets a new native Agora object, an audio engine or a signaling client, start only once every previous one
 * is fully released. Agora objects are freed in the background, so hanging up or disconnecting doesn't block
 * the main thread; creating the next one before that finishes isn't safe.
 * One per kind per process: after shutdown and reuse, a new one must also wait for the old one's release.
 * If a release is never reported, the next one starts anyway after [fallbackMillis].
 * Main thread only. [after] runs a block on the main thread after a delay. [what] names the kind in the log.
 */
internal class EngineRelease(
    private val fallbackMillis: Long = 5_000,
    private val what: String = "audio engine",
    private val after: (millis: Long, block: () -> Unit) -> Unit,
) {
    /** The releases in progress. */
    private val releasing = mutableSetOf<Int>()
    private var lastRelease = 0
    /** The owner whose start waits, and that start. */
    private var waiting: Pair<Any, () -> Unit>? = null

    /** Starts releasing one. [release] must call `done` on the main thread once it's released. */
    fun release(release: (done: () -> Unit) -> Unit) {
        val id = ++lastRelease
        releasing += id
        Log.i { "Releasing $what $id" }
        after(fallbackMillis) {
            if (id in releasing) {
                reportUnexpected("engine_release_late", mapOf("engine" to what, "waited_millis" to fallbackMillis.toString())) {
                    "The $what wasn't reported released after ${fallbackMillis}ms; starting the next one anyway"
                }
                finished(id)
            }
        }
        try { release { finished(id) } } catch (e: Exception) {
            finished(id)
            throw e
        }
    }

    /** Runs [owner]'s [start] now, or once the releases in progress are done. Replaces a start still waiting. */
    fun whenReleased(owner: Any, start: () -> Unit) {
        if (releasing.isEmpty()) return start()
        Log.i { "Waiting for ${releasing.size} $what release(s) before starting the next one" }
        waiting = owner to start
    }

    /** Drops [owner]'s start still waiting: it isn't wanted anymore. Another owner's start stays. */
    fun cancelWaiting(owner: Any) {
        if (waiting?.first === owner) waiting = null
    }

    private fun finished(id: Int) {
        if (!releasing.remove(id)) return
        Log.i { "${what.replaceFirstChar { it.uppercase() }} $id released" }
        if (releasing.isNotEmpty()) return
        waiting?.also { waiting = null }?.second?.invoke()
    }
}
