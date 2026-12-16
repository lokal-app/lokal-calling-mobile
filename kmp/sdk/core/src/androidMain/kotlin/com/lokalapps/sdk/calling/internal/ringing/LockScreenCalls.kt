package com.lokalapps.sdk.calling.internal.ringing

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import com.lokalapps.sdk.calling.CallHandle
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.LokalCallingSdk
import com.lokalapps.sdk.calling.isCallLink
import com.lokalapps.sdk.core.app.ActivityListener
import com.lokalapps.sdk.core.app.HostApp
import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Lets the app's screens show over the lock screen, and turn the screen on, while an incoming call rings and
 * until it ends. The full-screen alert then opens the app over the lock screen. When the call ends, it takes this
 * back, so the locked phone doesn't stay open on the app. A screen whose manifest sets `showWhenLocked` or
 * `turnScreenOn` itself is left alone.
 *
 * An app can limit this to its call screens: it marks them in its manifest with the meta-data [MARKER], set to true.
 * Then only marked screens show over the lock screen. With no screen marked, every screen does. Main thread only.
 */
internal class LockScreenCalls {
    private val scope = MainScope()
    /** The app's screens that are alive. */
    private val screens = mutableSetOf<Activity>()
    /** The screens this changed, so only these are changed back. */
    private val changed = mutableSetOf<Activity>()
    /** The call the screens show over the lock screen for, or null. */
    private var call: CallHandle? = null

    init {
        HostApp.addActivityListener(object : ActivityListener {
            override fun onCreated(activity: Activity, savedInstanceState: Bundle?) {
                screens += activity
                // Runs inside the screen's onCreate, which is where Android wants these set.
                call?.let { allow(activity, it) }
            }
            override fun onDestroyed(activity: Activity) { screens -= activity; changed -= activity }
        })
        HostApp.addIntentListener { intent -> if (LokalCallingSdk.isCallLink(intent)) openedByLink(intent) }
    }

    /** [call] rings: the app's screens may show over the lock screen until it ends. */
    fun during(call: CallHandle) {
        this.call = call
        lastUnmarkedOpen = null
        reported = false
        screens.forEach { allow(it, call) }
        scope.launch {
            call.state.first { it.status !is CallStatus.Ongoing }
            // Another call took over meanwhile.
            if (this@LockScreenCalls.call !== call) return@launch
            this@LockScreenCalls.call = null
            changed.toList().forEach(::restore)
            Log.i { "The call ended: the app's screens no longer show over the lock screen. callId=${call.callId}" }
        }
    }

    private fun allow(activity: Activity, call: CallHandle) {
        if (activity in changed) return
        try {
            if (!mayShow(activity)) return Log.d { "${activity.localClassName} isn't marked to show over the lock screen: left alone" }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                if (setByManifest(activity)) return Log.d { "${activity.localClassName} shows over the lock screen by its manifest: left alone" }
                activity.setShowWhenLocked(true)
                activity.setTurnScreenOn(true)
            } else {
                // Android 8.0 and older have only the window flags. Flags the app set itself are left alone.
                @Suppress("DEPRECATION")
                val flags = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                if (activity.window.attributes.flags and flags != 0) return Log.d { "${activity.localClassName} already shows over the lock screen: left alone" }
                activity.window.addFlags(flags)
            }
            changed += activity
            Log.i { "${activity.localClassName} shows over the lock screen during the call: callId=${call.callId}" }
            reportIfNotLimited(activity, call)
        } catch (e: Exception) {
            Log.unexpected("lock_screen_failed", mapOf("call_id" to call.callId, "step" to "allow"), e) { "Could not show ${activity.localClassName} over the lock screen" }
        }
    }

    private fun restore(activity: Activity) {
        changed -= activity
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                activity.setShowWhenLocked(false)
                activity.setTurnScreenOn(false)
            } else {
                @Suppress("DEPRECATION")
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
            }
        } catch (e: Exception) {
            Log.unexpected("lock_screen_failed", mapOf("step" to "restore"), e) { "Could not stop ${activity.localClassName} showing over the lock screen" }
        }
    }

    /**
     * Whether the screen's manifest sets `showWhenLocked` or `turnScreenOn`. Android keeps these in the screen's
     * flags but doesn't name them in its public API, so their values are written out here (`ActivityInfo`'s
     * FLAG_SHOW_WHEN_LOCKED and FLAG_TURN_SCREEN_ON, the same since Android 8.1).
     */
    private fun setByManifest(activity: Activity): Boolean {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.packageManager.getActivityInfo(activity.componentName, PackageManager.ComponentInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            activity.packageManager.getActivityInfo(activity.componentName, 0)
        }
        return info.flags and (MANIFEST_SHOW_WHEN_LOCKED or MANIFEST_TURN_SCREEN_ON) != 0
    }

    /** The app's screens that carry [MARKER], by class name. Null until read. Read once: a manifest can't change while the app runs. */
    private var marked: Set<String>? = null

    /** Whether [activity] may show over the lock screen: the app marked it, or marked none. The SDK's own answer screen always may. */
    private fun mayShow(activity: Activity): Boolean {
        if (activity is IncomingCallAnswerActivity) return true
        val marked = markedScreens(activity)
        return marked.isEmpty() || activity.componentName.className in marked
    }

    private fun markedScreens(context: Context): Set<String> = marked ?: readMarked(context).also { marked = it }

    private fun readMarked(context: Context): Set<String> {
        // Disabled screens too: one the app marked and then disabled still means "only marked screens".
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, flags)
        }
        val names = info.activities.orEmpty().filter { it.metaData?.getBoolean(MARKER, false) == true }.map { it.name }.toSet()
        if (names.isNotEmpty()) Log.i { "Only these screens show over the lock screen during a call: $names" }
        return names
    }

    /** The app's own screens this showed over the lock screen while none was marked, by class name. */
    private val shownUnmarked = mutableSetOf<String>()

    /**
     * Reports, once, an app that marks no screen and has had more than one over the lock screen during calls: its
     * other screens can then be reached on a locked phone. An app with one screen never gets this.
     */
    private fun reportIfNotLimited(activity: Activity, call: CallHandle) {
        if (activity is IncomingCallAnswerActivity || marked?.isEmpty() != true) return
        val before = shownUnmarked.size
        shownUnmarked += activity.componentName.className
        if (before != 1 || shownUnmarked.size != 2) return
        Log.unexpected("lock_screen_not_limited", mapOf("call_id" to call.callId, "activities" to shownUnmarked.joinToString(","))) {
            "More than one screen shows over the lock screen during calls: $shownUnmarked. To limit it to your call " +
                "screen, mark that activity in your manifest with the meta-data $MARKER set to true."
        }
    }

    /** When the call link last opened a screen that isn't marked, during [call], by the phone's uptime. */
    private var lastUnmarkedOpen: Long? = null
    /** Whether [call] already had its report. */
    private var reported = false

    /**
     * Reports, once a call, a call screen the app forgot to mark: the call link opened a screen that isn't marked,
     * no marked screen came up, and the link had to open it again within [REOPEN_MILLIS]. An unmarked screen that
     * passes the call on to a marked one isn't reported: the marked one is up by the next time the link opens.
     */
    private fun openedByLink(intent: Intent) {
        val call = call ?: return
        // A push can start the app for this call: the link then arrives before any screen was created, so the
        // markers are read here if they weren't yet.
        val marked = HostApp.application?.let(::markedScreens)?.takeIf { it.isNotEmpty() } ?: return
        val name = intent.component?.className ?: return
        if (name in marked || screens.any { it.componentName.className in marked }) return
        val now = SystemClock.elapsedRealtime()
        val again = lastUnmarkedOpen?.let { now - it < REOPEN_MILLIS } == true
        lastUnmarkedOpen = now
        if (!again || reported) return
        reported = true
        Log.unexpected("call_screen_not_marked", mapOf("call_id" to call.callId, "activity" to name, "marked" to marked.joinToString(","))) {
            "The call link opens $name, which isn't marked to show over the lock screen, so a locked phone doesn't show " +
                "the call. Mark it in your manifest with the meta-data $MARKER set to true. Marked: $marked. callId=${call.callId}"
        }
    }

    private companion object {
        /** The manifest meta-data an app puts on the screens that may show over the lock screen during a call. */
        const val MARKER = "com.lokalapps.sdk.calling.SHOW_OVER_LOCK_SCREEN"
        /** A second opening this soon after the first means the screen didn't stay up. */
        const val REOPEN_MILLIS = 5_000L
        const val MANIFEST_SHOW_WHEN_LOCKED = 0x800000
        const val MANIFEST_TURN_SCREEN_ON = 0x1000000
    }
}
