package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.summaries.MemorySummaryFiles
import com.lokalapps.sdk.calling.internal.audio.*
import com.lokalapps.sdk.calling.internal.phonecalls.*
import com.lokalapps.sdk.calling.internal.runtime.*

import com.lokalapps.sdk.calling.testkit.FakeCallingProvider
import com.lokalapps.sdk.calling.testkit.FakeProviderCall
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Shared fixture for the CallingRuntime suites. A base class keeps these generic helper names out of other test files. */
abstract class CallingRuntimeTestBase {
    protected val payload = buildJsonObject { put("peer", "remote-user") }
    protected val metadata = buildJsonObject { put("screen", "profile") }
    internal fun request(callId: String = "backend-call") = CallRequest(callId, CallingProvider.AGORA, payload, metadata)

    /** Stands in for Android's foreground service: records when core starts and stops it. */
    protected class RecordingAudio : BackgroundAudio {
        val log = mutableListOf<String>()
        override fun callStarted(call: CallHandle) { log += "start" }
        override fun callEnded() { log += "stop" }
    }

    /** Stands in for the OS: whether a phone call is ringing or in progress, and whether something records. */
    protected class FakePhoneCalls(var inCall: Boolean = false) : PhoneCalls {
        val onCall = MutableStateFlow(false)
        /** Something records, which counts as another call unless the SDK's own audio is ending. */
        var recording = false
        /** Whether the runtime says its call is held, once it watches. */
        var held: StateFlow<Boolean>? = null
        override fun active(ownAudioEnding: Boolean) = inCall || (recording && !ownAudioEnding)
        override fun answered(held: StateFlow<Boolean>) = onCall.also { this.held = held }
    }

    // internal, not public: CallingRuntime and FakeMicrophone are internal, and a protected class's public members would expose them.
    protected class Setup internal constructor(internal val runtime: CallingRuntime, val provider: FakeCallingProvider, val events: MutableList<CallingEvent>, val audio: RecordingAudio, internal val microphone: FakeMicrophone, val phone: FakePhoneCalls, internal val audioLog: RecordingAudioLog)

    /** The phone's own clock in tests that set [setup]'s `wallClock`: this start plus the test's virtual time. */
    protected val wallStart = 1_800_000_000_000L

    protected fun TestScope.setup(register: Boolean = true, microphoneAllowed: Boolean = true, wallClock: Boolean = false): Setup {
        val audio = RecordingAudio()
        val microphone = FakeMicrophone(granted = microphoneAllowed)
        val phone = FakePhoneCalls()
        val audioLog = RecordingAudioLog()
        val elapsed = { testScheduler.currentTime }
        val runtime = if (wallClock) CallingRuntime(backgroundScope, MemorySummaryFiles(), microphone, phone, audioLog, backgroundAudio = { audio }, wallMillis = { wallStart + elapsed() }, elapsedMillis = elapsed)
            else CallingRuntime(backgroundScope, MemorySummaryFiles(), microphone, phone, audioLog, backgroundAudio = { audio }, elapsedMillis = elapsed)
        val provider = FakeCallingProvider(backgroundScope)
        val events = mutableListOf<CallingEvent>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { runtime.events.collect { events += it } }
        if (register) runtime.register(provider)
        return Setup(runtime, provider, events, audio, microphone, phone, audioLog)
    }

    protected val CallHandle.status get() = state.value.status
    protected val CallHandle.phase get() = (status as? CallStatus.Ongoing)?.phase
    protected fun FakeCallingProvider.last(): FakeProviderCall = started.last()

    protected suspend fun Setup.connectAgain() = runtime.connectWith(ConnectRequest(listOf(ProviderConnect(CallingProvider.AGORA, buildJsonObject { put("user_id", "1001") }))))
}

/** Stands in for the platform's audio log: records when a call's logging starts and stops. */
internal class RecordingAudioLog : AudioLog {
    val log = mutableListOf<String>()
    override suspend fun follow(callId: String) {
        log += "follow $callId"
        try { awaitCancellation() } finally { log += "stop $callId" }
    }
}

/** Connects as the app does: the connect request provider gives [request], and the app calls connect. */
/** The app's connect with [request] as the backend's answer, asked for even when connected already. */
internal suspend fun CallingRuntime.connectWith(request: ConnectRequest?): ConnectResult {
    setConnectRequestProvider { request }
    return connect(forceFetchConfig = true)
}
