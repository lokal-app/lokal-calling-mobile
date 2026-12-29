package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.summaries.MemorySummaryFiles
import com.lokalapps.sdk.calling.internal.phonecalls.PhoneCalls
import com.lokalapps.sdk.calling.internal.ringing.IncomingCallAlerts
import com.lokalapps.sdk.calling.internal.runtime.*

import com.lokalapps.sdk.calling.testkit.FakeCallingProvider
import com.lokalapps.sdk.core.logging.Log
import com.lokalapps.sdk.core.testkit.RecordingLogger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

/** The push's data as the backend sends it: one entry, the SDK's key to the push's JSON. */
internal fun CallPush.toData(): Map<String, String> = mapOf(CallPush.DATA_KEY to toJson())

/** Pushes that wake the callee's app: their format, and how core hands them to the provider. */
@OptIn(ExperimentalCoroutinesApi::class)
class CallPushTest {
    private val now = 1_000_000L
    private val ring = CallPush(
        action = CallPushAction.RING, callId = "call-1", provider = CallingProvider.AGORA, expiresAt = now + 30_000,
        providerData = buildJsonObject { put("peer_id", 1001); put("channel_name", "room") },
        metadata = buildJsonObject { put("caller_name", "User A") },
    )

    private fun TestScope.setup(): Pair<CallingRuntime, FakeCallingProvider> {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), wallMillis = { now })
        val provider = FakeCallingProvider(backgroundScope)
        runtime.register(provider)
        return runtime to provider
    }

    @Test fun theFormatIsOneDataEntryHoldingJson() {
        // The backend builds this; keep it stable.
        assertEquals(
            mapOf("lokal_calling" to """{"action":"ring","call_id":"call-1","provider":"agora","expires_at":1030000,"provider_data":{"peer_id":1001,"channel_name":"room"},"metadata":{"caller_name":"User A"},"version":1}"""),
            ring.toData(),
        )
        assertEquals(
            """{"action":"cancel","call_id":"call-1","provider":"agora","version":1}""",
            CallPush(CallPushAction.CANCEL, "call-1", CallingProvider.AGORA).toJson(),
        )
    }

    @Test fun aCancelSaysHowTheCallEnds() {
        fun reasonOf(reason: String?): CallEndReason {
            val json = """{"action":"cancel","call_id":"c","provider":"agora"${reason?.let { ",\"reason\":\"$it\"" }.orEmpty()},"version":1}"""
            return assertIs<PushData.Valid>(readPush(mapOf(CallPush.DATA_KEY to json))).push.cancelReason
        }
        assertEquals(CallEndReason.CANCELLED, reasonOf(null))
        assertEquals(CallEndReason.CANCELLED, reasonOf("cancelled"))
        assertEquals(CallEndReason.ANSWERED_ELSEWHERE, reasonOf("answered_elsewhere"))
        assertEquals(CallEndReason.NO_ANSWER, reasonOf("no_answer"))
        // A reason from a newer backend still cancels.
        assertEquals(CallEndReason.CANCELLED, reasonOf("moved_to_video"))
    }

    @Test fun aPushOfATypeThisSdkDoesNotMakeIsIgnored() {
        fun read(type: String) = readPush(mapOf(CallPush.DATA_KEY to ring.toJson().replace("\"version\":1", "\"version\":1,\"call_type\":\"$type\"")))
        assertEquals(CallType.AUDIO, assertIs<PushData.Valid>(read("audio")).push.callType)
        assertEquals(CallType.AUDIO, ring.callType)
        // A video ring from a newer backend must not ring here as audio.
        assertEquals("call_type \"video\" isn't a type this SDK makes", assertIs<PushData.Invalid>(read("video")).reason)
    }

    @Test fun aRingIsHandedToItsProvider() = runTest {
        val (runtime, provider) = setup()
        assertTrue(runtime.handlePush(ring.toData() + ("other" to "app data"))); runCurrent()
        assertEquals(listOf(ring), provider.pushes)
    }

    @Test fun aCancelIsHandedToItsProvider() = runTest {
        val (runtime, provider) = setup()
        val cancel = CallPush(CallPushAction.CANCEL, "call-1", CallingProvider.AGORA)
        assertTrue(runtime.handlePush(cancel.toData())); runCurrent()
        assertEquals(listOf(cancel), provider.pushes)
    }

    @Test fun theAppsOwnPushesAreLeftToTheApp() = runTest {
        val (runtime, provider) = setup()
        assertFalse(runtime.handlePush(mapOf("title" to "Breaking news"))); runCurrent()
        assertTrue(provider.pushes.isEmpty())
    }

    @Test fun anUnusablePushIsTakenButIgnored() = runTest {
        val (runtime, provider) = setup()
        val unusable = listOf(
            "not json",
            """{"action":"ring","call_id":"call-1","provider":"agora","version":1}""",  // no expiresAt
            """{"action":"ring","call_id":" ","provider":"agora","expires_at":2000000,"version":1}""",
            """{"action":"ring","call_id":"call-1","provider":"unknown","expires_at":2000000,"version":1}""",
            """{"action":"ring","call_id":"call-1","provider":"agora","expires_at":2000000,"version":2}""",
        )
        unusable.forEach { assertTrue(runtime.handlePush(mapOf(CallPush.DATA_KEY to it)), it) }
        runCurrent()
        assertTrue(provider.pushes.isEmpty())
    }

    @Test fun newFieldsFromALaterSdkAreIgnored() = runTest {
        val (runtime, provider) = setup()
        val json = ring.toJson().replace("\"version\":1", "\"version\":1,\"newField\":true")
        assertTrue(runtime.handlePush(mapOf(CallPush.DATA_KEY to json))); runCurrent()
        assertEquals(listOf(ring), provider.pushes)
    }

    @Test fun aRingThatStoppedRingingIsIgnoredAndReported() = runTest {
        val log = RecordingLogger().also { Log.setLogger(it) }
        try {
            val (runtime, provider) = setup()
            // Over by more than a wrong clock would explain.
            assertTrue(runtime.handlePush(ring.copy(expiresAt = now - 64_000).toData())); runCurrent()
            assertTrue(provider.pushes.isEmpty())
            // A missed call: how late it came tells a slow push from a wrong clock.
            val report = log.entries.single { it.level == RecordingLogger.Level.NON_FATAL }
            assertEquals("ring_push_expired", report.extras["event"])
            assertEquals("call-1", report.extras["call_id"])
            assertEquals("agora", report.extras["provider"])
            assertEquals("${now - 64_000}", report.extras["expires_at"])
            assertEquals("$now", report.extras["now"])
            assertEquals("64000", report.extras["late_by_millis"])
        } finally {
            Log.setLogger(null)
        }
    }

    @Test fun aRingThatIsOverOnlyByAFastClockStillReachesItsProvider() = runTest {
        val log = RecordingLogger().also { Log.setLogger(it) }
        try {
            val (runtime, provider) = setup()
            // Dated 30 s ahead by the backend, on a phone whose clock is nearly a minute and a half fast.
            assertTrue(runtime.handlePush(ring.copy(expiresAt = now - 59_000).toData())); runCurrent()
            assertEquals(1, provider.pushes.size)
            assertTrue(log.entries.none { it.level == RecordingLogger.Level.NON_FATAL })
        } finally {
            Log.setLogger(null)
        }
    }

    @Test fun aRingWithAnUnusableTitleOrPhotoStillRingsWithoutThem() {
        val log = RecordingLogger().also { Log.setLogger(it) }
        try {
            val json = ring.toJson().replace("\"version\":1", "\"version\":1,\"title\":7,\"image_url\":\"http://example.com/a.png\"")
            val push = assertIs<PushData.Valid>(readPush(mapOf(CallPush.DATA_KEY to json))).push
            assertNull(push.title)
            assertNull(push.imageUrl)
            val reports = log.entries.filter { it.level == RecordingLogger.Level.NON_FATAL }
            assertEquals(listOf("title", "image_url"), reports.map { it.extras["key"] })
            assertTrue(reports.all { it.extras["event"] == "ignored_caller_data" && it.extras["source"] == "ring push" && it.extras["call_id"] == "call-1" })
        } finally {
            Log.setLogger(null)
        }
    }

    @Test fun anUnreadablePushStillReachesThePlatform() = runTest {
        val alerts = PushAlerts()
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), incomingAlerts = { alerts }, wallMillis = { now })
        // No runCurrent: iOS must show a call for a VoIP push, even one it can't read, before handlePush returns.
        assertTrue(runtime.handlePush(mapOf(CallPush.DATA_KEY to "not json")))
        assertTrue(runtime.handlePush(mapOf(CallPush.DATA_KEY to ring.toJson().replace("\"version\":1", "\"version\":2"))))
        assertEquals(listOf("unreadable push", "unreadable push"), alerts.heard)
    }

    /** What the platform's alerts hear. */
    private class PushAlerts : IncomingCallAlerts {
        val heard = mutableListOf<String>()
        override fun ringing(call: CallHandle) { heard += "ringing ${call.callId}" }
        override fun ringPushed(push: CallPush, expired: Boolean) { heard += "ring push ${push.callId}, expired=$expired" }
        override fun unreadablePushed() { heard += "unreadable push" }
        override fun cancelPushed(callId: String, reason: CallEndReason, provider: CallingProvider) { heard += "cancel push $callId" }
        override fun notRinging(callId: String) { heard += "not ringing $callId" }
    }

    @Test fun thePlatformHearsOfAPushBeforeHandlePushReturns() = runTest {
        val alerts = PushAlerts()
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), incomingAlerts = { alerts }, wallMillis = { now })
        runtime.register(FakeCallingProvider(backgroundScope))
        // No runCurrent: iOS must show a VoIP push's call before the app's push callback returns.
        runtime.handlePush(ring.toData())
        // Just over by this phone's clock, which may be fast: not expired. Over by a minute: expired.
        runtime.handlePush(ring.copy(expiresAt = now).toData())
        runtime.handlePush(ring.copy(expiresAt = now - 60_000).toData())
        runtime.handlePush(CallPush(CallPushAction.CANCEL, "call-1", CallingProvider.AGORA).toData())
        runtime.handlePush(mapOf("title" to "Breaking news"))
        assertEquals(listOf("ring push call-1, expired=false", "ring push call-1, expired=false", "ring push call-1, expired=true", "cancel push call-1"), alerts.heard)
    }

    @Test fun aCancelPushWithAReasonThisSdkDoesNotKnowIsReported() = runTest {
        val log = RecordingLogger().also { Log.setLogger(it) }
        try {
            val (runtime, _) = heard()
            val json = """{"action":"cancel","call_id":"call-1","provider":"agora","reason":"moved_to_video","version":1}"""
            assertTrue(runtime.handlePush(mapOf(CallPush.DATA_KEY to json))); runCurrent()
            val report = log.entries.single { it.level == RecordingLogger.Level.NON_FATAL }
            assertEquals("unknown_cancel_reason", report.extras["event"])
            assertEquals("moved_to_video", report.extras["reason"])
            assertEquals("call-1", report.extras["call_id"])
        } finally {
            Log.setLogger(null)
        }
    }

    /** A runtime that hears what the platform hears, with a disconnected provider unless [registered] is false. */
    private fun TestScope.heard(registered: Boolean = true, connectData: String? = null): Pair<CallingRuntime, PushAlerts> {
        val alerts = PushAlerts()
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), incomingAlerts = { alerts }, wallMillis = { now })
        if (registered) runtime.register(FakeCallingProvider(backgroundScope, connected = false))
        if (connectData != null) runtime.setConnectRequestProvider { ConnectRequest.fromJson(connectData) }
        return runtime to alerts
    }

    @Test fun aPushedCallItsProviderSaysIsOverEndsOnThePlatform() = runTest {
        val alerts = PushAlerts()
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), incomingAlerts = { alerts }, wallMillis = { now })
        val provider = FakeCallingProvider(backgroundScope).also { runtime.register(it) }
        runtime.handlePush(ring.toData()); runCurrent()
        provider.pushedCallIsOver("call-1"); runCurrent()
        assertEquals(listOf("ring push call-1, expired=false", "not ringing call-1"), alerts.heard)
    }

    @Test fun aCallWithNoPushThatItsProviderSaysIsOverChangesNothing() = runTest {
        val alerts = PushAlerts()
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), incomingAlerts = { alerts }, wallMillis = { now })
        val provider = FakeCallingProvider(backgroundScope).also { runtime.register(it) }
        provider.pushedCallIsOver("call-9"); runCurrent()
        assertEquals(emptyList(), alerts.heard)
    }

    @Test fun aRingPushThatCantRingEndsAtOnceOnThePlatform() = runTest {
        // The app doesn't include the provider.
        val (unregistered, first) = heard(registered = false)
        unregistered.handlePush(ring.toData()); runCurrent()
        assertEquals(listOf("ring push call-1, expired=false", "not ringing call-1"), first.heard)
        // No connect data source to connect it with.
        val (noSource, second) = heard()
        noSource.handlePush(ring.toData()); runCurrent()
        assertEquals("not ringing call-1", second.heard.last())
        // The backend's connect data doesn't list the provider.
        val (notListed, third) = heard(connectData = """{"providers":[]}""")
        notListed.handlePush(ring.toData()); runCurrent()
        assertEquals("not ringing call-1", third.heard.last())
    }

    @Test fun aRingPushThatCanRingIsLeftToRing() = runTest {
        val (runtime, alerts) = heard(connectData = """{"providers":[{"provider":"agora","provider_data":{"peer":"me"}}]}""")
        runtime.handlePush(ring.toData()); runCurrent()
        assertEquals(listOf("ring push call-1, expired=false"), alerts.heard)
    }

    @Test fun aRingPushForACallThatAlreadyEndedHereEndsOnThePlatform() = runTest {
        val alerts = PushAlerts()
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), incomingAlerts = { alerts }, wallMillis = { now })
        val provider = FakeCallingProvider(backgroundScope)
        runtime.register(provider); runCurrent()
        // The user declined, and the backend's ring push arrives a moment later.
        assertNotNull(provider.invite("call-1")); runCurrent()
        assertNotNull(runtime.currentCall.value).reject(); runCurrent()
        assertTrue(runtime.handlePush(ring.toData())); runCurrent()
        assertEquals(listOf("ringing call-1", "ring push call-1, expired=false", "not ringing call-1"), alerts.heard)
        assertTrue(provider.pushes.isEmpty())
        // Also once another call has taken its place.
        assertNotNull(provider.invite("call-2")); runCurrent()
        assertTrue(runtime.handlePush(ring.toData())); runCurrent()
        assertEquals("not ringing call-1", alerts.heard.last())
        assertEquals("call-2", runtime.currentCall.value?.callId)
    }

    @Test fun aRingPushForACallAlreadyAnsweredEndsOnThePlatformAndLeavesTheCallAlone() = runTest {
        val alerts = PushAlerts()
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), incomingAlerts = { alerts }, wallMillis = { now })
        val provider = FakeCallingProvider(backgroundScope)
        runtime.register(provider); runCurrent()
        assertNotNull(provider.invite("call-1")); runCurrent()
        val call = assertNotNull(runtime.currentCall.value)
        // While it still rings, the push is left to ring with it.
        assertTrue(runtime.handlePush(ring.toData())); runCurrent()
        assertEquals(listOf("ringing call-1", "ring push call-1, expired=false"), alerts.heard)
        assertEquals(listOf(ring), provider.pushes)
        assertIs<CommandResult.Accepted>(call.accept()); runCurrent()
        assertTrue(runtime.handlePush(ring.toData())); runCurrent()
        assertEquals("not ringing call-1", alerts.heard.last())
        assertEquals(1, provider.pushes.size)
        assertEquals(CallPhase.IN_CALL, (call.state.value.status as? CallStatus.Ongoing)?.phase)
    }

    @Test fun aCallTurnedDownAsBusyIsReportedToThePlatform() = runTest {
        val alerts = PushAlerts()
        val inCall = object : PhoneCalls { override fun active(ownAudioEnding: Boolean) = true }
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), inCall, incomingAlerts = { alerts }, wallMillis = { now })
        val provider = FakeCallingProvider(backgroundScope)
        runtime.register(provider); runCurrent()
        val invitation = assertNotNull(provider.invite()); runCurrent()
        assertEquals(listOf("not ringing ${invitation.context.callId}"), alerts.heard)
    }

    @Test fun aPushForAProviderThatIsNotRegisteredIsIgnored() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), wallMillis = { now })
        assertTrue(runtime.handlePush(ring.toData())); runCurrent()
    }
}
