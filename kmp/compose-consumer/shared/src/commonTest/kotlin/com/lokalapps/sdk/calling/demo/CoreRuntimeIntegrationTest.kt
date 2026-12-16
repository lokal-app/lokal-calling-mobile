package com.lokalapps.sdk.calling.demo

import com.lokalapps.sdk.core.CoreSdkInfo
import com.lokalapps.sdk.core.identity.SdkIdentity
import com.lokalapps.sdk.core.logging.Log
import com.lokalapps.sdk.core.logging.LokalLogger
import com.lokalapps.sdk.calling.metadata.m_core.SdkInfo
import kotlin.test.*

/** This consumer applies no producer plugin and declares no Core runtime dependency. */
class CoreRuntimeIntegrationTest {
    // Core installs its own printer until the host replaces it; put it back for the tests that follow.
    @AfterTest fun reset() = Log.setLogger(Log.defaultLogger)
    @Test fun allRuntimeApisAreAvailableAndAppLogsRemainUnprefixed() {
        assertEquals(SdkIdentity("com.lokalapps.sdk.core", "core"), CoreSdkInfo.identity)
        assertEquals("LokalCallingSDK", SdkInfo.nickname)
        val messages = mutableListOf<String>()
        assertSame(Log.defaultLogger, Log.currentLogger)
        val logger = object : FilteringTestLogger() {
            override fun i(tag: String?, forceLog: Boolean, message: () -> String) { messages += message() }
        }
        Log.setLogger(logger)
        assertSame(logger, Log.currentLogger)
        Log.i { "consumer" }
        assertEquals(listOf("consumer"), messages)
        Log.setLogger(null)
        assertNull(Log.currentLogger)
        var evaluations = 0
        Log.i(forceLog = true) { evaluations++; "disabled" }
        assertEquals(0, evaluations)
    }
}

/** Test-only filtering logger; unused levels deliberately leave messages unevaluated. */
private open class FilteringTestLogger : LokalLogger {
    override fun d(tag: String?, forceLog: Boolean, message: () -> String) {}
    override fun i(tag: String?, forceLog: Boolean, message: () -> String) {}
    override fun w(tag: String?, forceLog: Boolean, message: () -> String) {}
    override fun e(throwable: Throwable?, tag: String?, forceLog: Boolean, message: () -> String) {}
    override fun nonFatal(throwable: Throwable, extras: Map<String, String>, message: () -> String) {}
}
