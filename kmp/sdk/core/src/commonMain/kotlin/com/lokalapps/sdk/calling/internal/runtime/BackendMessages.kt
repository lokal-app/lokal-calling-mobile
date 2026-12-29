package com.lokalapps.sdk.calling.internal.runtime

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.core.logging.Log
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.withContext

/**
 * The backend's messages for the app. With a listener, each goes straight to it. With none, as when a push started
 * the app and its own code isn't running yet, the newest [KEPT_BACKEND_MESSAGES] are kept for the first listener.
 * [runtimeContext] is the runtime's own thread, where what is kept is read and changed. [disconnected] says whether a
 * provider was disconnected and isn't connected again yet.
 */
internal class BackendMessages(private val runtimeContext: CoroutineContext, private val disconnected: (CallingProvider) -> Boolean) {
    private val liveMessages = MutableSharedFlow<BackendMessage>(extraBufferCapacity = Channel.UNLIMITED)
    /**
     * Messages from the backend that came while nobody listened. The first listener gets them, in order, and then
     * they're gone: a later listener gets only what comes after. A provider's are dropped when it's disconnected,
     * so one user's messages never reach the next.
     */
    private val kept = ArrayDeque<BackendMessage>()
    // Each listener takes what was kept as it starts, before anything live, so only one listener gets them: the
    // first to ask. A listener is counted before it asks, so a message never falls between kept and live.
    val messages: SharedFlow<BackendMessage> = liveMessages.onSubscription {
        withContext(runtimeContext) { takeKept() }.forEach { emit(it) }
    }

    /** Hands a backend message to the app's listeners, or keeps it for the first one. */
    fun passOn(message: BackendMessage) {
        if (liveMessages.subscriptionCount.value > 0) { liveMessages.tryEmit(message); return }
        if (disconnected(message.provider)) {
            Log.i { "Nobody listens to the backend's messages, and ${message.provider.code} was disconnected and isn't connected again yet; not kept: body=${message.body}" }
            return
        }
        kept.addLast(message)
        if (kept.size > KEPT_BACKEND_MESSAGES) {
            val dropped = kept.removeFirst()
            Log.w { "Nobody listens to the backend's messages, and $KEPT_BACKEND_MESSAGES are kept already; dropped the oldest: provider=${dropped.provider.code}, body=${dropped.body}" }
        }
    }

    /** Drops the kept messages of [provider], or of every provider. */
    fun forgetKept(provider: CallingProvider? = null) {
        val before = kept.size
        kept.removeAll { provider == null || it.provider == provider }
        if (kept.size != before) Log.i { "Dropped ${before - kept.size} kept backend message(s): ${provider?.code ?: "every provider"} was disconnected" }
    }

    private fun takeKept(): List<BackendMessage> {
        if (kept.isEmpty()) return emptyList()
        Log.i { "Giving the first listener the ${kept.size} backend message(s) kept for it" }
        return kept.toList().also { kept.clear() }
    }
}

/** How many of the backend's messages are kept while nobody listens. */
private const val KEPT_BACKEND_MESSAGES = 20
