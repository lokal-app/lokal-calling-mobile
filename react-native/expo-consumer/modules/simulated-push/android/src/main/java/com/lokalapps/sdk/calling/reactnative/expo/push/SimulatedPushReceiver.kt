package com.lokalapps.sdk.calling.reactnative.expo.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.facebook.react.HeadlessJsTaskService
import com.lokalapps.sdk.calling.CallPush
import com.lokalapps.sdk.calling.CallPushAction
import com.lokalapps.sdk.calling.LokalCallingSdk
import kotlinx.serialization.json.Json

/**
 * Stands in for the app's FCM service, as the CMP demo's debug receiver does: the device relay sends the backend's
 * push data as string extras, and this hands them to the SDK natively, as an FCM service would. Like a high-priority
 * FCM message, it starts the app if it isn't running. A bounded service keeps the process active until ringing
 * ends; returning from the receiver immediately also lets a cancel push through.
 *
 * With the [JS_EXTRA] flag, it hands the push to JS instead, through [SimulatedPushJsService], as a push library such
 * as `@react-native-firebase/messaging` does.
 */
class SimulatedPushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val extras = intent.extras ?: return
        val data = extras.keySet().filter { it != JS_EXTRA }.mapNotNull { key -> extras.getString(key)?.let { key to it } }.toMap()
        if (data.containsKey(CallPush.DATA_KEY)) SimulatedPushData.latest = data
        if (intent.getBooleanExtra(JS_EXTRA, false)) {
            keepRinging(context, data)
            val service = Intent(context, SimulatedPushJsService::class.java)
            data.forEach { (key, value) -> service.putExtra(key, value) }
            context.startService(service)
            HeadlessJsTaskService.acquireWakeLockNow(context)
            return
        }
        if (!LokalCallingSdk.handlePush(data)) return
        keepRinging(context, data)
    }

    private fun keepRinging(context: Context, data: Map<String, String>) {
        val ring = data[CallPush.DATA_KEY]
            ?.let { runCatching { json.decodeFromString(CallPush.serializer(), it) }.getOrNull() }
            ?.takeIf { it.action == CallPushAction.RING } ?: return
        val expiresAt = ring.expiresAt ?: return
        if (expiresAt <= System.currentTimeMillis()) return
        context.startService(Intent(context, SimulatedRingService::class.java)
            .putExtra(SimulatedRingService.CALL_ID, ring.callId)
            .putExtra(SimulatedRingService.EXPIRES_AT, expiresAt))
    }

    companion object {
        /** A boolean extra: hand the push to JS instead of the SDK. */
        const val JS_EXTRA = "simulated_push_js"

        private val json = Json { ignoreUnknownKeys = true }
    }
}
