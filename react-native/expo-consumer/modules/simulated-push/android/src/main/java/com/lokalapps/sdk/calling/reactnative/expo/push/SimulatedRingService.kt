package com.lokalapps.sdk.calling.reactnative.expo.push

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.lokalapps.sdk.calling.CallPhase
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.CallingSettings
import com.lokalapps.sdk.calling.LokalCallingSdk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Test relay only. Once its receiver/headless task returns, Android can cache and freeze a ringing process,
 * delaying both the no-answer timer and the message to the caller. Keep a service until the ring ends, bounded
 * by the push deadline. This does not supply a Doze exemption or replace a production FCM integration.
 */
internal class SimulatedRingService : Service() {
    private val scope = MainScope()
    private val waiting = mutableMapOf<String, Job>()
    private var latestStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val callId = intent?.getStringExtra(CALL_ID)
        val remaining = ((intent?.getLongExtra(EXPIRES_AT, 0) ?: 0) - System.currentTimeMillis())
            .coerceAtMost(CallingSettings.MAX_RING_TIMEOUT_MILLIS)
        if (callId == null || remaining <= 0) {
            if (waiting.isEmpty()) stopSelfResult(latestStartId)
            return START_NOT_STICKY
        }
        if (waiting.containsKey(callId)) return START_NOT_STICKY
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                withTimeoutOrNull(remaining) {
                    // As long as the JS task may take to start and hand the push over; the push's own deadline still ends it.
                    val call = withTimeoutOrNull(SimulatedPushJsService.TIMEOUT_MILLIS) {
                        LokalCallingSdk.currentCall.first { it?.callId == callId }
                    } ?: return@withTimeoutOrNull
                    call.state.first { (it.status as? CallStatus.Ongoing)?.phase != CallPhase.INCOMING }
                }
            } finally {
                waiting.remove(callId)
                if (waiting.isEmpty()) stopSelfResult(latestStartId)
            }
        }
        waiting[callId] = job
        job.start()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    internal companion object {
        const val CALL_ID = "call_id"
        const val EXPIRES_AT = "expires_at"
    }
}
