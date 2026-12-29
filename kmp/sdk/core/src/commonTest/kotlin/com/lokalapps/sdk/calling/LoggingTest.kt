package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.summaries.MemorySummaryFiles
import com.lokalapps.sdk.calling.internal.audio.AudioLog
import com.lokalapps.sdk.calling.internal.runtime.*

import com.lokalapps.sdk.core.logging.LokalLogger
import com.lokalapps.sdk.core.logging.Log
import com.lokalapps.sdk.core.testkit.RecordingLogger
import com.lokalapps.sdk.core.testkit.RecordingLogger.Level
import com.lokalapps.sdk.core.identity.SdkIdentity
import com.lokalapps.sdk.calling.metadata.m_core.SdkInfo
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LoggingTest {
    private val prefix = "[${SdkInfo.nickname}]"

    @AfterTest fun resetLogger() { Log.setLogger(null) }

    @Test fun aFailedCallIsLoggedWithItsIdAndFullError() = runTest {
        val messages = mutableListOf<String>()
        Log.setLogger(object : FilteringTestLogger() {
            override fun w(tag: String?, forceLog: Boolean, message: () -> String) { messages += message() }
        })
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone())
        runtime.call(CallRequest("private-backend-id", CallingProvider.AGORA,
            buildJsonObject { put("rtc_token", "secret-token") },
            buildJsonObject { put("private", "host-metadata") }))
        runCurrent()
        assertEquals(listOf(
            "$prefix Call failed: provider=agora, callId=private-backend-id, " +
                "error=CallingError(code=UNSUPPORTED_PROVIDER, message=The selected provider is not registered., providerCode=null), duration=0s",
        ), messages)
    }

    @Test fun appRegistrationUsesCoreAndAllRuntimeApisAreExposedAutomatically() {
        val messages = mutableListOf<String>()
        Log.setLogger(object : FilteringTestLogger() {
            override fun i(tag: String?, forceLog: Boolean, message: () -> String) { messages += message() }
        })
        Log.i { "configured once" }
        assertEquals(listOf("$prefix configured once"), messages)
        // The one literal nickname: other tests derive the prefix, so only this line catches an unintended sdkNickname change.
        assertEquals(SdkIdentity("com.lokalapps.sdk.calling", "LokalCallingSDK"), SdkInfo.identity)
        Log.setLogger(null)
        Log.i { error("Disabled message evaluated") }
    }

    @Test fun aBrokenHostSinkDoesNotPreventATerminalFailure() = runTest {
        Log.setLogger(object : FilteringTestLogger() {
            override fun w(tag: String?, forceLog: Boolean, message: () -> String) { error("Host callback failed") }
        })
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone())
        runtime.call(CallRequest("call", CallingProvider.AGORA, buildJsonObject {}))
        runCurrent()
        assertEquals(CallingErrorCode.UNSUPPORTED_PROVIDER, (assertNotNull(runtime.currentCall.value).state.value.status as? CallStatus.Failed)?.error?.code)
    }

    @Test fun providerExceptionsAreLoggedWithTheirCause() = runTest {
        val log = RecordingLogger().also { Log.setLogger(it) }
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone()); val provider = ThrowingProvider()
        runtime.register(provider)
        provider.startThrows = true
        runtime.call(request()); runCurrent()
        val report = log.entries.single { it.level == Level.NON_FATAL }
        assertEquals("$prefix Provider contract violation: provider=agora, callId=private-backend-id, startCall() threw instead of failing the call", report.message)
        assertEquals("native call failure", report.throwable?.message)
        assertEquals("agora", report.extras["provider"])
        assertEquals("provider_start_call_threw", report.extras["event"])
        assertEquals("private-backend-id", report.extras["call_id"])
        provider.startThrows = false
        val call = runtime.call(request()); runCurrent()
        assertIs<CommandResult.Rejected>(call.microphone.setMuted(true))
        val commandError = log.entries.last { it.level == Level.NON_FATAL }
        assertEquals("$prefix Provider command threw: provider=agora, callId=private-backend-id, command=mute true", commandError.message)
        assertEquals("native mute failure", commandError.throwable?.message)
        assertEquals("provider_call_command_threw", commandError.extras["event"])
        assertEquals("mute true", commandError.extras["command"])
    }

    @Test fun lifecycleMilestonesAreLoggedWithAllCallData() = runTest {
        val log = RecordingLogger().also { Log.setLogger(it) }
        // Only the SDK's milestones: the phone's audio isn't logged here.
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), audioLog = AudioLog {}); val provider = ThrowingProvider()
        runtime.register(provider); runCurrent()
        runtime.call(request()); runCurrent()
        provider.invite("busy-incoming"); runCurrent()
        assertEquals(listOf(
            """$prefix Starting call: provider=agora, callId=private-backend-id, data={"rtc_token":"secret-token"}, metadata=null, pushWakesCallee=true""",
            "$prefix Ringing the other phone: provider=agora, callId=private-backend-id",
            "$prefix Call connected: provider=agora, callId=private-backend-id",
            "$prefix Rejecting incoming call as busy, another call is active: provider=agora, callId=busy-incoming",
        ), log.messages(Level.INFO))
        assertEquals("$prefix Provider busy reject threw: provider=agora, callId=busy-incoming", log.entries.single { it.level == Level.NON_FATAL }.message)

        val idle = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone()); val next = ThrowingProvider()
        idle.register(next); runCurrent()
        next.invite("incoming"); runCurrent()
        assertTrue(log.entries.any { it.level == Level.INFO && it.message == "$prefix Incoming call: provider=agora, callId=incoming, data={}, metadata=null" })
    }

    @Test fun connectAndCredentialsAreLoggedInFull() = runTest {
        val log = RecordingLogger().also { Log.setLogger(it) }
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone()); val provider = ThrowingProvider()
        runtime.register(provider)
        val connect = ConnectRequest(listOf(ProviderConnect(CallingProvider.AGORA, buildJsonObject { put("rtm_token", "secret-token") })))
        provider.connectThrows = true
        val applied = assertIs<ConnectResult.Applied>(runtime.connectWith(connect))
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, assertIs<ProviderOutcome.Failed>(applied.providers.getValue(CallingProvider.AGORA)).error.code)
        val connectFailure = log.entries.single { it.level == Level.NON_FATAL }
        assertEquals("native connect failure", connectFailure.throwable?.message)
        assertEquals(mapOf("event" to "provider_command_threw", "provider" to "agora", "command" to "connect"), connectFailure.extras - "sdk" - "sdkNickname" - "sdkModule")
        assertTrue(log.entries.any { it.level == Level.INFO && it.message == """$prefix Connecting: provider=agora, data={"rtm_token":"secret-token"}, settings=${CallingSettings()}""" })
        assertTrue(log.entries.any {
            it.level == Level.WARN &&
                it.message == "$prefix Connect failed: provider=agora, error=CallingError(code=PROVIDER_FAILURE, message=Provider connect failed., providerCode=null)"
        })
        provider.connectThrows = false
        runtime.connect()
        assertTrue(log.entries.any { it.level == Level.INFO && it.message == "$prefix Connected: provider=agora" })
        assertEquals("$prefix Connect done: Applied(providers={AGORA=Online}, unknownProviders=[])", log.entries.last { it.level == Level.INFO }.message)
        val source = assertNotNull(provider.credentials)
        val ask = buildJsonObject { put("scope", "media") }
        source.request(ask)
        val missing = log.entries.last { it.level == Level.NON_FATAL }
        assertEquals("""$prefix Credentials requested but no credential provider is set: provider=agora, data={"scope":"media"}""", missing.message)
        // Logs hide nothing: the request is in the report too.
        assertEquals("""{"scope":"media"}""", missing.extras["data"])
        runtime.setCredentialProvider { error("backend down") }
        source.request(ask)
        assertEquals("""$prefix Credential provider threw: provider=agora, data={"scope":"media"}""", log.entries.last { it.level == Level.ERROR }.message)
        runtime.setCredentialProvider { CredentialAnswer.fromJson(buildJsonObject { put("rtc_token", "fresh-token") }) }
        source.request(ask)
        assertEquals("""$prefix The app gave credentials: provider=agora, answer={"rtc_token":"fresh-token"}""", log.entries.last { it.level == Level.DEBUG }.message)
    }

    @Test fun aSecondHandlerInstanceIsReported() = runTest {
        val log = RecordingLogger().also { Log.setLogger(it) }
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone())
        runtime.register(ThrowingProvider()); runtime.register(ThrowingProvider())
        val second = log.entries.single { it.level == Level.NON_FATAL }
        assertEquals("$prefix Ignoring a second handler instance: provider=agora", second.message)
        assertEquals("second_provider_instance", second.extras["event"])
    }

    private fun request() = CallRequest("private-backend-id", CallingProvider.AGORA, buildJsonObject { put("rtc_token", "secret-token") })
}

/** Connects outgoing calls at once; selected commands throw to exercise the runtime's diagnostics. */
private class ThrowingProvider : CallingProviderHandler {
    override val provider = CallingProvider.AGORA
    override val metadata = ProviderMetadata("test-module", mapOf("test" to "test-vendor"))
    private val invitations = MutableSharedFlow<ProviderCall>(extraBufferCapacity = 8)
    override val incomingCalls = invitations
    var startThrows = false
    var connectThrows = false
    var credentials: CredentialSource? = null
    override val connection = MutableStateFlow(ProviderConnection())
    override suspend fun connect(providerData: JsonObject, credentials: CredentialSource, settings: CallingSettings): CommandResult {
        if (connectThrows) error("native connect failure")
        this.credentials = credentials
        return CommandResult.Accepted
    }
    override fun startCall(callId: String, providerData: JsonObject, metadata: JsonObject?, pushWakesCallee: Boolean, callType: CallType, caller: Caller): ProviderCall {
        if (startThrows) error("native call failure")
        return ThrowingCall(ProviderCallContext(callId, providerData, metadata = metadata), CallPhase.IN_CALL)
    }
    fun invite(callId: String) { invitations.tryEmit(ThrowingCall(ProviderCallContext(callId, buildJsonObject {}), CallPhase.INCOMING)) }
    override fun setStartOnSpeaker(enabled: Boolean) {}
    override suspend fun disconnect() = CommandResult.Accepted
    override fun dispose() {}
}

private class ThrowingCall(override val context: ProviderCallContext, phase: CallPhase) : ProviderCall {
    override val state = MutableStateFlow<ProviderCallState>(ProviderCallState.Ongoing(phase))
    override suspend fun accept() = CommandResult.Accepted
    override suspend fun reject(reason: RejectReason): CommandResult = error("native reject failure")
    override suspend fun hangup(): CommandResult { state.value = ProviderCallState.Ended(CallEndReason.LOCAL_HANGUP); return CommandResult.Accepted }
    override suspend fun end(reason: CallEndReason): CommandResult { state.value = ProviderCallState.Ended(reason); return CommandResult.Accepted }
    override suspend fun fail(error: CallingError): CommandResult { state.value = ProviderCallState.Failed(error); return CommandResult.Accepted }
    override suspend fun setMicrophoneMuted(muted: Boolean): CommandResult = error("native mute failure")
    override suspend fun selectAudioRoute(route: AudioRoute) = CommandResult.Accepted
}

/** Test-only filtering logger; unused levels deliberately leave messages unevaluated. */
private open class FilteringTestLogger : LokalLogger {
    override fun d(tag: String?, forceLog: Boolean, message: () -> String) {}
    override fun i(tag: String?, forceLog: Boolean, message: () -> String) {}
    override fun w(tag: String?, forceLog: Boolean, message: () -> String) {}
    override fun e(throwable: Throwable?, tag: String?, forceLog: Boolean, message: () -> String) {}
    override fun nonFatal(throwable: Throwable, extras: Map<String, String>, message: () -> String) {}
}
