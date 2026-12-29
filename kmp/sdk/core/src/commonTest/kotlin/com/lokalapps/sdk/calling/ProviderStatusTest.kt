package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.summaries.MemorySummaryFiles
import com.lokalapps.sdk.calling.internal.runtime.*
import com.lokalapps.sdk.calling.metadata.m_core.SdkInfo

import com.lokalapps.sdk.calling.testkit.FakeCallingProvider
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class ProviderStatusTest {
    private fun request() = CallRequest("backend-call", CallingProvider.AGORA, buildJsonObject { put("peer", "remote-user") })
    private fun TestScope.collect(runtime: CallingRuntime) = mutableListOf<CallingEvent>().also { list ->
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { runtime.events.collect { list += it } }
    }

    @Test fun providerWireCodeHasOneSourceForJsonAndLookup() {
        assertEquals("\"agora\"", Json.encodeToString(CallingProvider.serializer(), CallingProvider.AGORA))
        assertEquals("agora", CallingProvider.AGORA.code)
        assertEquals(CallingProvider.AGORA, CallingProvider.fromCode("agora"))
        assertNull(CallingProvider.fromCode("unknown"))
    }

    @Test fun statusRechecksReadinessAndKeepsMetadataWithoutStartingCalls() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone())
        assertTrue(runtime.providerStatus().available.isEmpty())
        assertTrue(runtime.providerStatus().unavailable.isEmpty())
        val provider = FakeCallingProvider(backgroundScope).apply { ready = false }
        runtime.register(provider)
        val initial = runtime.providerStatus()
        assertEquals(SdkInfo.version, initial.callingSdkVersion)
        assertTrue(initial.available.isEmpty())
        val unavailable = initial.unavailable.single()
        assertSame(provider.metadata, unavailable.metadata)
        assertEquals("not_ready", unavailable.reasonCode)
        provider.ready = true
        val ready = runtime.providerStatus()
        assertTrue(ready.unavailable.isEmpty())
        assertSame(provider.metadata, ready.available.single().metadata)
        assertTrue(provider.started.isEmpty())
        assertTrue(initial.available.isEmpty()) // Earlier reports are snapshots, not live containers.
    }

    @Test fun structurallyUnavailableProviderRejectsCallsWithTheSameReason() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone()); val events = collect(runtime)
        val metadata = ProviderMetadata("module-1", mapOf("vendor" to "2"), mapOf("platform" to "unsupported-test-platform"))
        runtime.registerUnavailable(CallingProvider.AGORA, "unsupported_platform", "Unavailable on this platform.", metadata)
        val report = runtime.providerStatus()
        assertSame(metadata, report.unavailable.single().metadata)
        val id = runtime.call(request()).callId; runCurrent()
        val failure = assertIs<CallingEvent.CallFailed>(events.single())
        assertEquals(id, failure.callId)
        assertEquals(CallingErrorCode.PROVIDER_UNAVAILABLE, failure.error.code)
        assertEquals("unsupported_platform", failure.error.providerCode)
        assertEquals("Unavailable on this platform.", failure.error.message)
    }

    @Test fun callTimeReadinessIsCheckedAgain() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone()); val provider = FakeCallingProvider(backgroundScope); val events = collect(runtime)
        runtime.register(provider)
        assertEquals(1, runtime.providerStatus().available.size)
        provider.ready = false
        runtime.call(request()); runCurrent()
        assertEquals("not_ready", assertIs<CallingEvent.CallFailed>(events.single()).error.providerCode)
        assertTrue(provider.started.isEmpty())
    }

    @Test fun throwingReadinessIsReportedWithoutLeakingTheException() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone()); val provider = FakeCallingProvider(backgroundScope).apply { readinessThrows = true }
        val events = collect(runtime)
        runtime.register(provider)
        val report = runtime.providerStatus()
        assertEquals("readiness_check_failed", report.unavailable.single().reasonCode)
        assertFalse("private-native-error" in report.toJson())
        runtime.call(request()); runCurrent()
        assertEquals("readiness_check_failed", assertIs<CallingEvent.CallFailed>(events.single()).error.providerCode)
        assertTrue(provider.started.isEmpty())
    }

    @Test fun registeredHandlerTakesPrecedenceOverStructuralUnavailableEntry() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone()); val provider = FakeCallingProvider(backgroundScope)
        runtime.registerUnavailable(provider.provider, "unsupported_platform", "Unavailable", provider.metadata)
        runtime.register(provider)
        assertEquals(1, runtime.providerStatus().available.size)
        assertTrue(runtime.providerStatus().unavailable.isEmpty())
    }

    @Test fun aSecondHandlerInstanceForTheSameProviderIsIgnored() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone())
        val first = FakeCallingProvider(backgroundScope); val second = FakeCallingProvider(backgroundScope)
        runtime.register(first); runtime.register(first); runtime.register(second); runCurrent()
        runtime.call(request()); runCurrent()
        assertEquals(1, first.started.size)
        assertTrue(second.started.isEmpty())
    }

    @Test fun statusJsonIncludesBuildMetadataReasonsAndStableProviderCodes() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone())
        runtime.register(FakeCallingProvider(backgroundScope).apply { ready = false })
        val report = runtime.providerStatus()
        val json = Json.parseToJsonElement(report.toJson()).jsonObject
        assertEquals(SdkInfo.version, json.getValue("calling_sdk_version").jsonPrimitive.content)
        val item = json.getValue("unavailable").jsonArray.single().jsonObject
        assertEquals("agora", item.getValue("provider").jsonPrimitive.content)
        assertEquals("not_ready", item.getValue("reason_code").jsonPrimitive.content)
        assertEquals("test-module", item.getValue("metadata").jsonObject.getValue("module_version").jsonPrimitive.content)
        assertEquals("test-vendor", item.getValue("metadata").jsonObject.getValue("vendor_sdk_versions").jsonObject.getValue("test").jsonPrimitive.content)
        assertEquals(report, Json.decodeFromString<ProviderStatusReport>(report.toJson()))
        assertFalse("extras" in Json.parseToJsonElement(Json.encodeToString(ProviderMetadata.serializer(), ProviderMetadata("1", mapOf("vendor" to "2")))).jsonObject)
    }

    // configurableProviders: what this app includes, connected or not.

    @Test fun configurableProvidersListRegisteredProvidersWhetherConnectedOrNot() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone())
        assertTrue(runtime.configurableProviders().providers.isEmpty())
        val provider = FakeCallingProvider(backgroundScope, connected = false)
        runtime.register(provider)
        val configurable = runtime.configurableProviders()
        assertEquals(SdkInfo.version, configurable.callingSdkVersion)
        assertEquals(listOf(ConfigurableProvider(CallingProvider.AGORA, provider.metadata)), configurable.providers)
        // Not ready, yet configurable.
        assertEquals("not_connected", runtime.providerStatus().unavailable.single().reasonCode)
    }

    @Test fun aModuleOnAnUnsupportedPlatformIsNotConfigurable() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone())
        runtime.registerUnavailable(CallingProvider.AGORA, "unsupported_platform", "Unavailable on this platform.", ProviderMetadata("1", mapOf("vendor" to "2")))
        assertTrue(runtime.configurableProviders().providers.isEmpty())
    }

    @Test fun configurableProvidersJsonUsesProviderCodesAndSnakeCase() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone())
        runtime.register(FakeCallingProvider(backgroundScope))
        val json = Json.parseToJsonElement(runtime.configurableProviders().toJson()).jsonObject
        assertEquals(SdkInfo.version, json.getValue("calling_sdk_version").jsonPrimitive.content)
        val item = json.getValue("providers").jsonArray.single().jsonObject
        assertEquals("agora", item.getValue("provider").jsonPrimitive.content)
        assertEquals("test-vendor", item.getValue("metadata").jsonObject.getValue("vendor_sdk_versions").jsonObject.getValue("test").jsonPrimitive.content)
    }
}
