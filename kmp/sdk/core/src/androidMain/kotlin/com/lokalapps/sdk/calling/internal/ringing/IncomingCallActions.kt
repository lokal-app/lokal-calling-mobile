package com.lokalapps.sdk.calling.internal.ringing

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Opened by the notification's Answer button. A screen of the app is needed: Android lets the app use the
 * microphone, and ask for it, only while one is in front. It answers the call, opens the app, which shows the
 * call, and closes. It has no window of its own.
 */
internal class IncomingCallAnswerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val callId = intent.getStringExtra(AndroidIncomingCallAlerts.EXTRA_CALL_ID)
        val call = AndroidIncomingCallAlerts.ringingCall(callId)
        // Finished first, so Android skips it when it looks for the app's top screen: the app's screen below it is
        // then on top, and gets the deep link in onNewIntent.
        finish()
        if (callId != null) AndroidIncomingCallAlerts.openAppIntent(this, callId)?.let(::startActivity)
        if (call == null) {
            Log.i { "Answer tapped, but the call is no longer ringing: callId=$callId" }
            // Left showing, for example by an earlier run of the app: nothing else would remove it.
            AndroidIncomingCallAlerts.dismiss(this, callId)
        } else {
            Log.i { "Answering from the notification: callId=$callId" }
            MainScope().launch {
                val result = call.accept()
                Log.d { "Answer from the notification: callId=$callId, result=$result" }
            }
        }
    }
}

/** How long a notification button's broadcast waits for the call to decline or hang up. */
internal const val NOTIFICATION_ACTION_WAIT_MILLIS = 5_000L

/** The notification's Decline button: rejects the call without opening the app. */
internal class IncomingCallDeclineReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val callId = intent.getStringExtra(AndroidIncomingCallAlerts.EXTRA_CALL_ID)
        val call = AndroidIncomingCallAlerts.ringingCall(callId) ?: run {
            Log.i { "Decline tapped, but the call is no longer ringing: callId=$callId" }
            return AndroidIncomingCallAlerts.dismiss(context, callId)
        }
        Log.i { "Declining from the notification: callId=$callId" }
        val done = goAsync()
        MainScope().launch {
            try {
                // Android gives a broadcast only a few seconds: a provider slow to decline must not hold it.
                val result = withTimeoutOrNull(NOTIFICATION_ACTION_WAIT_MILLIS) { call.reject() }
                Log.d { "Decline from the notification: callId=$callId, result=${result ?: "not done in time"}" }
            }
            finally { done.finish() }
        }
    }
}
