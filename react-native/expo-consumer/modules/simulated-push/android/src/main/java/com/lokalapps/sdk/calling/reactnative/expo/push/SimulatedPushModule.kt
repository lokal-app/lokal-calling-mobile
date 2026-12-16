package com.lokalapps.sdk.calling.reactnative.expo.push

import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

class SimulatedPushModule : Module() {
    override fun definition() = ModuleDefinition {
        Name("SimulatedPush")
        Function("lastPush") { SimulatedPushData.latest }
    }
}

internal object SimulatedPushData {
    @Volatile internal var latest: Map<String, String>? = null
}
