package com.lokalapps.sdk.calling.internal.ringing

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Platform operations and callbacks are confined to one dedicated worker; stop never waits for that worker. */
internal class RingtonePlayer<T : Any>(
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    private val create: () -> T,
    private val preparePlayer: (T, () -> Unit, (Exception) -> Unit) -> Unit,
    private val startPlayer: (T) -> Unit,
    private val stopPlayer: (T) -> Unit,
    private val releasePlayer: (T) -> Unit,
    private val closeWorker: () -> Unit,
    private val onFailure: (Exception) -> Unit,
) {
    private val stopped = AtomicBoolean(false)
    private var player: T? = null
    private var opened = false
    private var disposed = false

    internal fun prepare() {
        scope.launch(worker) {
            if (opened || disposed) return@launch
            opened = true
            if (stopped.get()) return@launch cleanup()
            try {
                val next = create().also { player = it }
                preparePlayer(next, { prepared() }, { error -> failed(error) })
            } catch (error: CancellationException) {
                stopped.set(true)
                cleanup()
                throw error
            } catch (error: Exception) {
                failed(error)
            }
        }
    }

    internal fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        scope.launch(worker) { cleanup() }
    }

    private fun prepared() {
        scope.launch(worker) {
            if (!stopped.get()) {
                try {
                    player?.let(startPlayer)
                } catch (error: CancellationException) {
                    stopped.set(true)
                    cleanup()
                    throw error
                } catch (error: Exception) {
                    failed(error)
                }
            }
        }
    }

    private fun failed(error: Exception) {
        scope.launch(worker) {
            if (stopped.compareAndSet(false, true)) {
                try {
                    onFailure(error)
                } finally {
                    cleanup()
                }
            }
        }
    }

    private fun cleanup() {
        if (disposed) return
        disposed = true
        val previous = player
        player = null
        try {
            if (previous != null) {
                try {
                    stopPlayer(previous)
                } catch (_: IllegalStateException) {
                    // An asynchronously preparing or failed player may not accept stop.
                } finally {
                    releasePlayer(previous)
                }
            }
        } finally {
            closeWorker()
        }
    }
}
