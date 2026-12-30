package com.lokalapps.sdk.calling.internal.ringing

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import com.lokalapps.sdk.calling.CallHandle
import com.lokalapps.sdk.calling.Caller
import com.lokalapps.sdk.calling.CallPhase
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.LokalCallingSdk
import com.lokalapps.sdk.calling.CallingSettings
import com.lokalapps.sdk.calling.core.R
import com.lokalapps.sdk.calling.internal.callNotificationColor
import com.lokalapps.sdk.core.app.HostApp
import com.lokalapps.sdk.core.permissions.Permission
import com.lokalapps.sdk.calling.internal.telecom.TelecomCalls
import com.lokalapps.sdk.core.permissions.PermissionState
import com.lokalapps.sdk.core.permissions.Permissions
import com.lokalapps.sdk.core.logging.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/**
 * Shows an incoming call while none of the app's screens is visible: a call notification with Answer and Decline,
 * and a full-screen alert over the lock screen. It goes away when the app comes to the front (the app's own screen
 * shows the call then) or the call stops ringing. The notification is silent: [AndroidRingtone] plays the ringtone
 * and vibrates for every ringing call, whether the app is open or not. Main thread only.
 *
 * Answer opens [IncomingCallAnswerActivity], which answers and opens the app. Decline rejects without opening it.
 * The full-screen alert and a tap on the notification open the app with [openAppIntent], and the app shows the call.
 */
internal class AndroidIncomingCallAlerts(private val app: Application) : IncomingCallAlerts {
    private val scope = MainScope()
    /**
     * The whole app's lifecycle, from AndroidX: started while one of its screens is visible. It waits about 0.7 s
     * before saying the app left, so a screen recreated on rotation doesn't count as leaving.
     */
    private val appLifecycle get() = ProcessLifecycleOwner.get().lifecycle
    private val inFront get() = appLifecycle.currentStateFlow.map { it.isAtLeast(Lifecycle.State.STARTED) }
    private fun inFront() = appLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    private val lockScreen = LockScreenCalls()
    private val ringtone = AndroidRingtone(app)
    private val telecom = TelecomCalls(app, scope)

    init {
        // After the app's own startup, so its logger hears the report.
        scope.launch { removeLeftovers() }
    }

    /**
     * Runs when the app's process starts, before any call can ring here: a ring waits for a connection. A call notification still showing was left
     * by an earlier process that ended while it rang (say, Android stopped the app). It can't be swiped away and its
     * ringtone loops, so it's removed.
     */
    private fun removeLeftovers() {
        try {
            notifications.activeNotifications.filter { it.id == NOTIFICATION_ID }.forEach { left ->
                notifications.cancel(left.tag, NOTIFICATION_ID)
                Log.unexpected("ring_outlived_process", mapOf("call_id" to left.tag.orEmpty())) {
                    "Removed a call notification left by an earlier run of the app: callId=${left.tag}"
                }
            }
        } catch (e: Exception) {
            Log.unexpected("incoming_alert_failed", mapOf("step" to "remove_leftovers"), e) { "Could not check for call notifications left by an earlier run" }
        }
    }

    override fun handled(callId: String) { ringtone.silence(callId, "the user answering or declining") }

    override fun outgoing(call: CallHandle) { telecom.track(call) }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun ringing(call: CallHandle) {
        telecom.track(call)
        lockScreen.during(call)
        // Rings when the user can see the call: a screen of the app, or the notification.
        val front = inFront()
        val mayRing = incomingCallRingingAllowed(front, LokalCallingSdk.options.foregroundRingingEnabled)
        ringtone.ring(call) { mayRing && (inFront() || ringingOff(app) == null) }
        scope.launch {
            var posted = false
            ringingNotification(
                visible = ringAlert(call.state, inFront).onEach { posted = false },
                updates = call.caller.withPhotos(),
                show = { (caller, photo) ->
                    if (!inFront() && (call.state.value.status as? CallStatus.Ongoing)?.phase == CallPhase.INCOMING) {
                        if (posted) update(call, caller, photo) else posted = show(call, caller, photo)
                    }
                },
                hide = { hide(call) },
            )
        }
    }

    private val notifications get() = app.getSystemService(NotificationManager::class.java)

    /** Posts the notification, and returns whether it did. */
    private fun show(call: CallHandle, caller: Caller, photo: Bitmap?): Boolean {
        val keys = mapOf("call_id" to call.callId, "provider" to call.context.call.provider.code, "android_version" to "${Build.VERSION.SDK_INT}")
        // The app should have checked canRingInBackground and asked earlier: this call is missed unless the app opens.
        ringingOff(app)?.let { off ->
            Log.unexpected("ring_blocked", keys + ("reason" to off.key)) {
                "Can't ring in the background: ${off.text}, callId=${call.callId}. Check canRingInBackground earlier."
            }
            return false
        }
        try {
            post(call, caller, photo, again = false)
            Log.i { "Ringing in the background: callId=${call.callId}" }
            // Only decides what's logged, so it runs after the notification is up.
            scope.launch { reportFullScreen(call, keys) }
            return true
        } catch (e: Exception) {
            Log.unexpected("incoming_alert_failed", mapOf("call_id" to call.callId), e) { "Could not show the incoming call: callId=${call.callId}" }
            return false
        }
    }

    /**
     * Logs when the ringing call can't open full screen over the lock screen. Lokal Core's state covers Android's
     * permission and setting, and Xiaomi's and vivo's own lock-screen switch.
     */
    private suspend fun reportFullScreen(call: CallHandle, keys: Map<String, String>) {
        try {
            when {
                Permissions.state(Permission.FullScreen) == PermissionState.GRANTED -> Unit
                // The app's manifest removed the permission: full screen is off on purpose.
                AndroidFullScreen.removedByApp(app) -> Log.i { "Ringing as a notification only: the app's manifest removed full screen. callId=${call.callId}" }
                else -> Log.unexpected("ring_without_full_screen", keys) {
                    "Ringing as a notification only: the app may not open calls full screen over the lock screen. Ask earlier with Lokal Core's Permissions.request(Permission.FullScreen). callId=${call.callId}"
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.unexpected("incoming_alert_failed", mapOf("call_id" to call.callId, "step" to "full_screen_check"), e) {
                "Could not check full screen for the ringing call: callId=${call.callId}"
            }
        }
    }

    /** Shows the caller's new name or photo. Posted again silently: the ringtone carries on. */
    private fun update(call: CallHandle, caller: Caller, photo: Bitmap?) {
        // Answered, declined or ended meanwhile: the notification is gone, and an update would bring it back.
        if ((call.state.value.status as? CallStatus.Ongoing)?.phase != CallPhase.INCOMING) {
            return Log.d { "Caller update dropped: the call stopped ringing, callId=${call.callId}" }
        }
        try {
            post(call, caller, photo, again = true)
            Log.i { "Updated the ringing call's caller: callId=${call.callId}, name=${caller.name}, photo=${photo != null}" }
        } catch (e: Exception) {
            Log.unexpected("incoming_alert_failed", mapOf("call_id" to call.callId, "step" to "update"), e) { "Could not update the incoming call: callId=${call.callId}" }
        }
    }

    private fun hide(call: CallHandle) { notifications.cancel(call.callId, NOTIFICATION_ID) }

    /** Android refused the call style in this process: the ring uses plain Answer and Decline buttons from then on. */
    @Volatile private var callStyleRefused = false

    /**
     * Posts the ring: in Android's call style, or with plain buttons when Android refuses that. It does for an app
     * that removed the full-screen permission, as the call style needs a full-screen intent. Throws when the plain
     * one is refused too.
     */
    private fun post(call: CallHandle, caller: Caller, photo: Bitmap?, again: Boolean) {
        if (!callStyleRefused) {
            try {
                return notifications.notify(call.callId, NOTIFICATION_ID, notification(call, caller, photo, again, callStyle = true))
            } catch (e: Exception) {
                callStyleRefused = true
                Log.w {
                    "Android refused the call style notification; ringing with plain Answer and Decline buttons: callId=${call.callId}, androidVersion=${Build.VERSION.SDK_INT}, error=$e"
                }
            }
        }
        notifications.notify(call.callId, NOTIFICATION_ID, notification(call, caller, photo, again, callStyle = false))
    }

    private fun notification(call: CallHandle, caller: Caller, photo: Bitmap?, again: Boolean, callStyle: Boolean): Notification {
        val name = caller.name ?: app.getString(R.string.lokal_calling_incoming_unknown_caller)
        val open = openAppIntent(app, call.callId)?.let {
            PendingIntent.getActivity(app, call.callId.hashCode() + 1, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val answer = PendingIntent.getActivity(
            app, call.callId.hashCode(),
            Intent(app, IncomingCallAnswerActivity::class.java)
                .setAction("com.lokalapps.sdk.calling.ANSWER.${call.callId}")
                .putExtra(EXTRA_CALL_ID, call.callId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val decline = PendingIntent.getBroadcast(
            app, call.callId.hashCode(),
            Intent(app, IncomingCallDeclineReceiver::class.java)
                .setAction("com.lokalapps.sdk.calling.DECLINE.${call.callId}")
                .putExtra(EXTRA_CALL_ID, call.callId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = ringBuilder()
            .setSmallIcon(R.drawable.lokal_calling_ic_call)
            .setColor(app.callNotificationColor())
            .setContentTitle(name)
            .setContentText(app.getString(R.string.lokal_calling_incoming_title))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setAutoCancel(false)
            // No call rings longer, so Android 8 and later remove it even if the app's process ends while it rings.
            // Android 7 ignores it: there the next start of the app removes it (removeLeftovers).
            .setTimeoutAfter(CallingSettings.MAX_RING_TIMEOUT_MILLIS)
            // An update to the caller mustn't start the ringtone over.
            .setOnlyAlertOnce(again)
            .apply { if (photo != null) setLargeIcon(photo) }
            .apply { if (open != null) { setContentIntent(open); setFullScreenIntent(open, true) } }
        if (open != null && callStyle) {
            // Android's call style: the caller with Answer and Decline buttons. AndroidX draws it before Android 12
            // too. Android 12 and newer accept it only with a full-screen intent (or from a foreground service),
            // which an app that removed the permission doesn't have: [post] then asks for the plain buttons.
            val person = Person.Builder().setName(name).setImportant(true).apply { if (photo != null) setIcon(IconCompat.createWithBitmap(photo)) }.build()
            builder.setStyle(NotificationCompat.CallStyle.forIncomingCall(person, decline, answer))
        } else {
            builder.addAction(NotificationCompat.Action.Builder(null, app.getString(R.string.lokal_calling_incoming_decline), decline).build())
            builder.addAction(NotificationCompat.Action.Builder(null, app.getString(R.string.lokal_calling_incoming_answer), answer).build())
        }
        return builder.build()
    }

    /** Created once; subsequent notifications preserve the user's channel settings. [AndroidRingtone] supplies sound. */
    private val ringingChannel by lazy {
        val compat = NotificationManagerCompat.from(app)
        compat.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName(app.getString(R.string.lokal_calling_incoming_channel_name))
                .setSound(null, null)
                .setVibrationEnabled(false)
                .build(),
        )
        CHANNEL_ID
    }

    private fun ringBuilder(): NotificationCompat.Builder =
        NotificationCompat.Builder(app, ringingChannel)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

    companion object {
        private const val CHANNEL_ID = "lokal_calling_ringing"
        private const val NOTIFICATION_ID = 0x10CA3
        /** The call an Answer or Decline intent is about. */
        const val EXTRA_CALL_ID = "com.lokalapps.sdk.calling.CALL_ID"

        /** The deep link's query parameter with the call's ID. The app needn't read it: it shows `currentCall`. It's there for the logs. */
        const val CALL_ID_PARAMETER = "call_id"

        /**
         * With only NEW_TASK, an app already running in the background comes to the front but its screen never gets
         * the intent, so the call's ID is lost. SINGLE_TOP hands it to that screen's `onNewIntent` when it's the
         * app's top screen.
         */
        private const val OPEN_APP_FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP

        /**
         * Opens the app for [callId]: its call deep link, `<CALL_URL>?call_id=<callId>`, with ACTION_VIEW. React
         * Native's `Linking` reads a URL only from ACTION_VIEW. Without a deep link in the manifest, or with one no
         * screen of the app handles, it opens the app's launch screen, with no call ID.
         */
        fun openAppIntent(context: Context, callId: String): Intent? {
            val link = CallUrl.value?.takeIf { callUrlOpens(context, it) }?.let { url ->
                Intent(Intent.ACTION_VIEW, url.buildUpon().appendQueryParameter(CALL_ID_PARAMETER, callId).build()).setPackage(context.packageName)
            }
            val intent = link ?: context.packageManager.getLaunchIntentForPackage(context.packageName)
            return intent?.addFlags(OPEN_APP_FLAGS)
        }

        /** Whether a screen of the app opens its call deep link. Looked up once: the manifest can't change while the app runs. */
        @Volatile private var callUrlOpens: Boolean? = null
        private fun callUrlOpens(context: Context, url: Uri): Boolean = callUrlOpens
            ?: (Intent(Intent.ACTION_VIEW, url).setPackage(context.packageName).resolveActivity(context.packageManager) != null).also { opens ->
                callUrlOpens = opens
                if (!opens) Log.unexpected("call_url_unhandled", mapOf("url" to url.toString())) {
                    "No screen of the app opens its call deep link $url: opening its launch screen instead. Add an intent filter for it."
                }
            }

        /**
         * Why a call can't ring in the background, or null if it can: notifications are off for the app (on Android
         * 13 and newer, also when it lacks `POST_NOTIFICATIONS`), or the user turned off its incoming-call channel
         * (Android 8 and newer; Android 7 has no channels). Before the first ring the channel doesn't exist yet, and
         * counts as on.
         */
        fun ringingOff(app: Application): RingingOff? {
            val notifications = NotificationManagerCompat.from(app)
            return when {
                !notifications.areNotificationsEnabled() -> RingingOff.NOTIFICATIONS
                // Null on Android 7, which has no channels.
                notifications.getNotificationChannelCompat(CHANNEL_ID)?.importance == NotificationManagerCompat.IMPORTANCE_NONE -> RingingOff.CHANNEL
                else -> null
            }
        }

        /** Removes [callId]'s call notification, for an Answer or Decline that came after the call stopped ringing. */
        fun dismiss(context: Context, callId: String?) {
            context.getSystemService(NotificationManager::class.java).cancel(callId, NOTIFICATION_ID)
        }

        /** The ringing call with this ID, if it's still ringing. */
        fun ringingCall(callId: String?): CallHandle? {
            val call = com.lokalapps.sdk.calling.LokalCallingSdk.currentCall.value ?: return null
            if (callId == null || call.callId != callId) return null
            return call.takeIf { (it.state.value.status as? CallStatus.Ongoing)?.phase == CallPhase.INCOMING }
        }
    }
}

/** Why a call can't ring in the background. [key] is the non-fatal's `reason`. */
internal enum class RingingOff(val key: String, val text: String) {
    NOTIFICATIONS("notifications_off", "notifications are turned off for the app"),
    CHANNEL("channel_off", "the app's incoming-call notifications are turned off"),
}

internal actual fun platformCanRingInBackground(): Boolean {
    // Without Core's app context, notification access cannot be checked.
    val app = HostApp.application ?: return false.also {
        Log.unexpected("core_startup_hook_missing", mapOf("check" to "background_ringing")) { "Can't check background ringing: Lokal Core's startup hook didn't run" }
    }
    return AndroidIncomingCallAlerts.ringingOff(app) == null
}
