package com.lokalapps.sdk.calling.demo

import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.LokalCallingSdk
import com.lokalapps.sdk.calling.openedForCall
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val app get() = application as DemoApplication
    private val controller get() = app.controller
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android 13+ hides notifications until the user allows them. Lokal Core asks, and answers at once if allowed.
        if (savedInstanceState == null) controller.inspector.askNotifications()
        setContent {
            CallingApp(controller)
        }
        // Only on a fresh launch: Android making the screen again must not start a running test from the beginning.
        if (savedInstanceState == null && applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 && intent.getBooleanExtra("callingSmokeTest", false)) {
            val selected = intent.getStringExtra("callingSmokeUser")
            // The SDK asks for the microphone itself; a refusal shows up as a PERMISSION_REQUIRED call failure.
            // `--es callingSmokeMode e10` runs test E10 (shut down mid-call, then call again at once) instead.
            if (selected != null && intent.getStringExtra("callingSmokeMode") == "e10") controller.startShutdownTest(selected)
            else if (selected != null) controller.startDeviceSmokeTest(selected)
            else android.util.Log.e("LokalCallingDemo", "CALLING_SMOKE FAIL_USER_OR_WORKSPACE_DATA")
        }
        // The SDK's call notification (Answer, a tap, the full-screen alert) opened the app through the deep link
        // `lokaldemo://call?call_id=<id>` in the manifest. The SDK hears the link and gives the call to show.
        lifecycleScope.launch { LokalCallingSdk.openedForCall.collect(controller::openedForCall) }
    }
}
