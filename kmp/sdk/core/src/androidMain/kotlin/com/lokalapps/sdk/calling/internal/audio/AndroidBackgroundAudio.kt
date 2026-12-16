package com.lokalapps.sdk.calling.internal.audio

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.IBinder
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.lokalapps.sdk.calling.CallHandle
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.Caller
import com.lokalapps.sdk.calling.CallingOptions
import com.lokalapps.sdk.calling.LokalCallingSdk
import com.lokalapps.sdk.calling.core.R
import com.lokalapps.sdk.calling.internal.callNotificationColor
import com.lokalapps.sdk.calling.internal.ringing.AndroidIncomingCallAlerts
import com.lokalapps.sdk.calling.internal.ringing.NOTIFICATION_ACTION_WAIT_MILLIS
import com.lokalapps.sdk.calling.internal.ringing.withPhotos
import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs [CallInProgressService] while a call is in progress, so Android lets the app keep using
 * the microphone in the background, and keeps its notification up to date with the call. Called on the main thread.
 */
internal class AndroidBackgroundAudio(private val context: Context) : BackgroundAudio {
    private val scope = MainScope()
    private var following: Job? = null
    private var startingAgain: Job? = null

    private fun service() = Intent(context, CallInProgressService::class.java)

    override fun callStarted(call: CallHandle) {
        // Android 14 refuses a microphone service without the permission, so check first.
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // A call asks for the microphone before it starts, so this shouldn't happen.
            return Log.unexpected("background_audio_no_microphone", mapOf("call_id" to call.callId)) {
                "No microphone permission, so the call-in-progress service isn't started; the call has no microphone in the background: callId=${call.callId}"
            }
        }
        CallInProgressService.wanted = true
        CallInProgressService.call = OngoingCall(call.callId, call.caller.value, photo = null, connectedAtMillis = call.state.value.connectedAtMillis)
        start()
        // Android gives a service started from the background no microphone, so the start fails when the user left
        // the app while the call was still setting up. It's started again when the app is next in front.
        startingAgain?.cancel()
        // Undispatched, so it starts watching here and now: the first value is then where the app was when start()
        // ran, and a move to the front right after it isn't mistaken for that first value.
        startingAgain = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            ProcessLifecycleOwner.get().lifecycle.currentStateFlow.map { it.isAtLeast(Lifecycle.State.STARTED) }.distinctUntilChanged().drop(1).collect { inFront ->
                if (inFront && CallInProgressService.wanted && !CallInProgressService.inForeground) {
                    Log.i { "The call-in-progress service isn't running; starting it now the app is in front: callId=${call.callId}" }
                    start()
                }
            }
        }
        following?.cancel()
        following = scope.launch {
            combine(call.caller.withPhotos(), call.state.map { it.connectedAtMillis }.distinctUntilChanged()) { (caller, photo), connectedAt ->
                OngoingCall(call.callId, caller, photo, connectedAt)
            }.collect(CallInProgressService::show)
        }
    }

    /** Starts [CallInProgressService], a foreground service. Android 8 and later stop a service started this way unless it comes to the foreground. */
    private fun start() {
        try { ContextCompat.startForegroundService(context, service()) }
        catch (e: Exception) { Log.unexpected("background_service_failed", mapOf("step" to "start"), e) { "Could not start the call-in-progress service; the call has no microphone in the background" } }
    }

    override fun callEnded() {
        following?.cancel()
        following = null
        startingAgain?.cancel()
        startingAgain = null
        CallInProgressService.wanted = false
        CallInProgressService.call = null
        // Stopping before the service reaches the foreground can crash some Android versions.
        // In that case the service stops itself as soon as it gets there.
        if (CallInProgressService.inForeground) context.stopService(service())
    }
}

/** What the notification shows of the call: the caller, their photo, and when it connected (null until then). */
internal data class OngoingCall(val callId: String, val caller: Caller, val photo: Bitmap?, val connectedAtMillis: Long?)

/**
 * A microphone foreground service that runs while a call is in progress. It does no work itself:
 * it tells Android the app is in a call, so the microphone and audio keep working in the background.
 *
 * Its notification is Android's ongoing-call style: the caller's name and photo, the time since the call connected,
 * and Hang up; without Hang up ([CallingOptions.showHangUpInNotification]), a plain one with the caller and the time. Tapping it opens the call screen (the call deep link), else the app. Its texts, icon and accent color
 * are SDK resources, which an app replaces by defining resources with the same names.
 *
 * It keeps the app running when the user removes it from Recents, so the call goes on, unless the app chose
 * [CallingOptions.endCallWhenAppClosed].
 */
internal class CallInProgressService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running = this
        foreground()
        // The call may have ended while the service was starting.
        if (!wanted || !inForeground) stopSelf()
        return START_NOT_STICKY
    }

    /** Shows [call]'s notification. Through the service, so Android keeps it a foreground service's, as call style needs. */
    private fun foreground() {
        try {
            // The type is needed from Android 10, and ignored before.
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            inForeground = true
        } catch (e: Exception) {
            Log.unexpected("background_service_failed", mapOf("step" to "foreground"), e) { "Android refused the call-in-progress service the microphone; the call has no microphone in the background" }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        LokalCallingSdk.appClosed()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        inForeground = false
        if (running === this) running = null
        super.onDestroy()
    }

    private fun notification(): Notification {
        // Android 7 has no channels: there the notification sets its own priority.
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW).setName(getString(R.string.lokal_calling_channel_name)).build(),
        )
        val shown = call
        val opens = (shown?.let { AndroidIncomingCallAlerts.openAppIntent(this, it.callId) } ?: packageManager.getLaunchIntentForPackage(packageName))
            ?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSmallIcon(R.drawable.lokal_calling_ic_call)
            .setColor(callNotificationColor())
            .setContentTitle(getString(R.string.lokal_calling_notification_title))
            .setContentText(getString(R.string.lokal_calling_notification_text))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply { if (opens != null) setContentIntent(opens) }
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (shown != null) {
            val name = shown.caller.name ?: getString(R.string.lokal_calling_notification_title)
            // The time since the call connected; before that, the text says the call is in progress.
            shown.connectedAtMillis?.let { builder.setWhen(it).setShowWhen(true).setUsesChronometer(true) }
            if (!LokalCallingSdk.options.showHangUpInNotification) {
                // Call style needs Hang up, so without it the notification is a plain one.
                return builder.setContentTitle(name).apply { if (shown.photo != null) setLargeIcon(shown.photo) }.build()
            }
            val person = Person.Builder().setName(name).setImportant(true)
                .apply { if (shown.photo != null) setIcon(IconCompat.createWithBitmap(shown.photo)) }.build()
            val hangUp = PendingIntent.getBroadcast(
                this, shown.callId.hashCode(),
                Intent(this, OngoingCallHangUpReceiver::class.java)
                    .setAction("com.lokalapps.sdk.calling.HANG_UP.${shown.callId}")
                    .putExtra(AndroidIncomingCallAlerts.EXTRA_CALL_ID, shown.callId),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            // Android's call style: the caller and Hang up. AndroidX draws it before Android 12 too.
            builder.setStyle(NotificationCompat.CallStyle.forOngoingCall(person, hangUp))
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "lokal_calling_calls"
        private const val NOTIFICATION_ID = 0x10CA1

        /** Whether a call still needs the service. Main thread only. */
        var wanted = false
        /** Whether the service has reached the foreground and may be stopped safely. Main thread only. */
        var inForeground = false
        /** The call the notification shows. Main thread only. */
        var call: OngoingCall? = null
        /** The running service, to update its notification. Main thread only. */
        private var running: CallInProgressService? = null

        /** Shows [call] in the notification, now if the service runs, else once it starts. */
        fun show(call: OngoingCall) {
            this.call = call
            running?.takeIf { inForeground }?.foreground()
        }
    }
}

/** The ongoing-call notification's Hang up: ends that call, if it's still the one going on, without opening the app. */
internal class OngoingCallHangUpReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val callId = intent.getStringExtra(AndroidIncomingCallAlerts.EXTRA_CALL_ID)
        val call = LokalCallingSdk.currentCall.value?.takeIf { it.callId == callId && it.state.value.status is CallStatus.Ongoing }
            ?: return Log.i { "Hang up tapped, but the call is no longer going on: callId=$callId" }
        Log.i { "Hanging up from the notification: callId=$callId" }
        val done = goAsync()
        MainScope().launch {
            try {
                // Android gives a broadcast only a few seconds: a provider slow to hang up must not hold it.
                val result = withTimeoutOrNull(NOTIFICATION_ACTION_WAIT_MILLIS) { call.hangup() }
                Log.d { "Hang up from the notification: callId=$callId, result=${result ?: "not done in time"}" }
            }
            finally { done.finish() }
        }
    }
}
