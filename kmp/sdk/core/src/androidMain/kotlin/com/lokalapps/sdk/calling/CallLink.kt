package com.lokalapps.sdk.calling

import android.content.Intent
import com.lokalapps.sdk.calling.internal.ringing.CallUrl
import com.lokalapps.sdk.core.app.HostApp
import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * Whether [intent] is your app's call deep link (the manifest's `com.lokalapps.sdk.calling.CALL_URL`), which the
 * SDK opens from its call notification: `ACTION_VIEW`, the same scheme and host, and a path that starts with the
 * link's. It tells the link apart from your app's other links. It means only "show the call screen": show
 * [LokalCallingSdk.currentCall], since any app can open the link. False when the app names no call deep link.
 * Android only.
 */
public fun LokalCallingSdk.isCallLink(intent: Intent): Boolean {
    val url = CallUrl.value ?: return false
    val data = intent.data ?: return false
    return intent.action == Intent.ACTION_VIEW && data.scheme == url.scheme && data.host == url.host &&
        data.path.orEmpty().startsWith(url.path.orEmpty())
}

/**
 * The calls the SDK's call notification opened the app for: a tap, its full-screen alert, or Answer, through your
 * call deep link. Show each one's call screen. It's [LokalCallingSdk.currentCall] when you collect it, if it's still
 * going on; never anything from the link, which any app can open. A link that came before you collect, as when a push
 * started the app, waits and then comes once. Collect it in one place, from your main screen, for the app's life.
 * Android only; on iOS, CallKit shows the call.
 */
public val LokalCallingSdk.openedForCall: Flow<CallHandle> get() = CallLinks.app.opened

/**
 * The call deep link, as calls to show. Only the latest link waits: they all mean "show the call". [ongoingCall] is
 * read when the link is collected, not when it came, so a call that ended meanwhile isn't shown.
 */
internal class CallLinks(private val ongoingCall: () -> CallHandle?) {
    // One link waits at most; a later one while it waits is dropped. A link a collector took but never got, as it was
    // cancelled meanwhile, waits again: React Native stops collecting when a JS listener goes, even right after it came.
    private val links = Channel<Unit>(capacity = 1, onUndeliveredElement = { linked() })

    val opened: Flow<CallHandle> = links.receiveAsFlow().mapNotNull {
        ongoingCall() ?: run {
            Log.i { "Opened by the call link, but no call is going on: nothing to show" }
            null
        }
    }

    fun linked() { links.trySend(Unit) }

    companion object {
        val app = CallLinks { LokalCallingSdk.currentCall.value?.takeIf { it.state.value.status is CallStatus.Ongoing } }

        /** Hears the call deep link through Core, from app start. */
        fun watch() {
            HostApp.addIntentListener { intent ->
                if (!LokalCallingSdk.isCallLink(intent)) return@addIntentListener
                Log.i { "Opened by the call link ${intent.data}" }
                app.linked()
            }
        }
    }
}
