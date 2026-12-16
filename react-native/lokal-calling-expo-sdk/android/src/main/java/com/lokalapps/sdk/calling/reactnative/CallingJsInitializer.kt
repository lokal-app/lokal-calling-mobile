package com.lokalapps.sdk.calling.reactnative

import android.content.Context
import androidx.startup.Initializer
import com.lokalapps.sdk.core.app.SdkInitializer

/** Calling's app-start hook, through Core: gives the SDK its JS stand-in providers before any JS runs ([JsProviders]). */
internal class CallingJsInitializer : SdkInitializer<Unit>() {
    override fun start(context: Context) {
        JsProviders.start()
    }

    override fun dependencies() = emptyList<Class<out Initializer<*>>>()
}
