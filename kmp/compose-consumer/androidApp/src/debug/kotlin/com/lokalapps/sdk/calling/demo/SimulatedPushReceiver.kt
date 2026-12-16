package com.lokalapps.sdk.calling.demo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.lokalapps.sdk.calling.CallPush
import com.lokalapps.sdk.calling.CallPushAction
import com.lokalapps.sdk.calling.LokalCallingSdk
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/**
 * Stands in for the app's FCM service in debug builds: tools/simulate_push.py sends the backend's push data as
 * string extras, and this hands them to the SDK as an FCM service would. Like a high-priority FCM message, it
 * starts the app if it isn't running. For a ring, it keeps the app busy until the call rings, so the SDK can
 * connect first. It lets go as soon as it can, because Android delivers the next push only after that.
 */
class SimulatedPushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val extras = intent.extras ?: return
        val data = extras.keySet().mapNotNull { key -> extras.getString(key)?.let { key to it } }.toMap()
        if (!LokalCallingSdk.handlePush(data)) return
        val ring = data[CallPush.DATA_KEY]
            ?.let { runCatching { json.decodeFromString(CallPush.serializer(), it) }.getOrNull() }
            ?.takeIf { it.action == CallPushAction.RING } ?: return
        val pending = goAsync()
        val scope = MainScope()
        scope.launch {
            withTimeoutOrNull(BUSY_MILLIS) { LokalCallingSdk.currentCall.first { it?.callId == ring.callId } }
            pending.finish()
            scope.cancel()
        }
    }

    private companion object {
        /** Android allows a receiver about 10 seconds; FCM gives its service a similar window. */
        const val BUSY_MILLIS = 9_000L
        val json = Json { ignoreUnknownKeys = true }
    }
}
