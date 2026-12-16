@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.lokalapps.sdk.calling.demo

import com.lokalapps.sdk.calling.demo.controller.CallController
import com.lokalapps.sdk.calling.demo.data.*

import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

fun MainViewController(controller: CallController): UIViewController = ComposeUIViewController {
    CallingApp(controller)
}
/** The timeline records the provider status when the controller starts. */
fun makeController(): CallController = CallController()

/** The SDK asks for the microphone itself; a refusal shows up as a PERMISSION_REQUIRED call failure. */
fun startDeviceSmokeTest(controller: CallController, userId: String) = controller.startDeviceSmokeTest(userId)

/** Test E10: shut down mid-call, connect again and call again at once. */
fun startShutdownTest(controller: CallController, userId: String) = controller.startShutdownTest(userId)
