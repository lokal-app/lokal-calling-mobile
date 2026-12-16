package com.lokalapps.sdk.calling.internal.ringing

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.view.KeyEvent
import android.view.Window
import androidx.core.content.ContextCompat
import com.lokalapps.sdk.core.app.ActivityListener
import com.lokalapps.sdk.core.app.HostApp
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/**
 * How the user silences a ringing call, as the phone's own calls do. The ringtone stops; the call keeps ringing on
 * screen, and Answer and Decline still work.
 * - A volume key, while one of the app's screens is in front: each screen's window key handling is wrapped. While a
 *   call [ringing], the screens take every volume key press: the first silences the ring, and none changes the volume.
 * - The power key, or a volume key with the app in the background: [presses], while collected.
 */
internal class RingSilencers(
    private val app: Application,
    private val ringing: () -> Boolean,
    private val silence: (why: String) -> Unit,
) {
    init {
        HostApp.addActivityListener(object : ActivityListener {
            override fun onResumed(activity: Activity) = takeVolumeKeys(activity)
        })
    }

    /**
     * Says why the user silenced the ring: the screen went off (the power key), or the ring volume changed (a volume
     * key with the app in the background). Collecting registers the receivers; cancelling removes them.
     */
    fun presses(): Flow<String> = merge(
        broadcasts(Intent.ACTION_SCREEN_OFF).map { "the power key" },
        // Not in Android's public API, but sent for every volume change. The ring stream's means a volume key.
        broadcasts(VOLUME_CHANGED_ACTION)
            .filter { it.getIntExtra(EXTRA_STREAM_TYPE, -1) == AudioManager.STREAM_RING }
            .map { "a volume key (background)" },
    )

    private fun broadcasts(action: String): Flow<Intent> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { trySend(intent) }
        }
        // Exported: these broadcasts come from the system, not this app.
        ContextCompat.registerReceiver(app, receiver, IntentFilter(action), ContextCompat.RECEIVER_EXPORTED)
        awaitClose { app.unregisterReceiver(receiver) }
    }

    /** Wraps [activity]'s window key handling, once. */
    private fun takeVolumeKeys(activity: Activity) {
        val window = activity.window ?: return
        val original = window.callback ?: return
        if (Proxy.isProxyClass(original.javaClass) && Proxy.getInvocationHandler(original) is VolumeKeys) return
        window.callback = Proxy.newProxyInstance(Window.Callback::class.java.classLoader, arrayOf(Window.Callback::class.java), VolumeKeys(original)) as Window.Callback
    }

    /** A screen's key handling: volume keys while a call rings are taken here, everything else goes to [original]. */
    private inner class VolumeKeys(private val original: Window.Callback) : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            val key = (args?.singleOrNull() as? KeyEvent)?.takeIf { method.name == "dispatchKeyEvent" }
            if (key != null && takes(key)) return true
            return try {
                method.invoke(original, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }

        private fun takes(key: KeyEvent): Boolean {
            if (key.keyCode !in VOLUME_KEYS || !ringing()) return false
            if (key.action == KeyEvent.ACTION_DOWN) silence("a volume key")
            return true
        }
    }

    private companion object {
        val VOLUME_KEYS = setOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE)
        // AudioManager's hidden VOLUME_CHANGED_ACTION and its stream extra.
        const val VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION"
        const val EXTRA_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
    }
}
