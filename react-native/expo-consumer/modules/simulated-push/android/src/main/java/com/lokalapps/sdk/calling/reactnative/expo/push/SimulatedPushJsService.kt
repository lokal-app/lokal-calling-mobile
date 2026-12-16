package com.lokalapps.sdk.calling.reactnative.expo.push

import android.content.Intent
import com.facebook.react.HeadlessJsTaskService
import com.facebook.react.bridge.Arguments
import com.facebook.react.jstasks.HeadlessJsTaskConfig

/**
 * Test only. Hands a push to JS the way `@react-native-firebase/messaging`'s background handler does: a headless JS
 * task, which starts React Native if it isn't running. The task (`src/push/SimulatedPush.ts`) passes the push's data to
 * `LokalCalling.handlePush`. The device relay picks this path with `--js-push`.
 */
class SimulatedPushJsService : HeadlessJsTaskService() {
    override fun getTaskConfig(intent: Intent?): HeadlessJsTaskConfig? {
        val extras = intent?.extras ?: return null
        return HeadlessJsTaskConfig(TASK, Arguments.fromBundle(extras), TIMEOUT_MILLIS, true)
    }

    companion object {
        /** The task's name in `AppRegistry.registerHeadlessTask`. */
        const val TASK = "SimulatedPush"
        /** Startup budget; SimulatedRingService owns the process lifetime once the call rings. */
        const val TIMEOUT_MILLIS = 20_000L
    }
}
