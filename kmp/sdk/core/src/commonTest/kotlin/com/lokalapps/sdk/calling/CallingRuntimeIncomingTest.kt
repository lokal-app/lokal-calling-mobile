package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.summaries.MemorySummaryFiles
import com.lokalapps.sdk.calling.internal.runtime.*

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import com.lokalapps.sdk.calling.testkit.FakeCallingProvider
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CallingRuntimeIncomingTest : CallingRuntimeTestBase() {
    @Test fun aCallThatRingsDuringAConnectTakesThatConnectsTelecomSwitch() = runTest {
        val s = setup(); runCurrent()
        fun connect(telecom: Boolean) = ConnectRequest(
            listOf(ProviderConnect(CallingProvider.AGORA, buildJsonObject { put("user_id", "1001") })), CallingSettings(androidTelecomEnabled = telecom))
        // The backend turned Telecom off. The connect reaches the provider and waits there.
        val gate = CompletableDeferred<Unit>()
        s.provider.connectGate = gate
        val connecting = launch { s.runtime.connectWith(connect(telecom = false)) }; runCurrent()
        s.provider.connectGate = null
        s.provider.invite("early"); runCurrent()
        val early = assertIs<RuntimeCall>(s.runtime.currentCall.value)
        // Read as the call starts to ring, which is when Telecom would be told.
        assertFalse(early.androidTelecom())
        gate.complete(Unit); connecting.join(); runCurrent()
        early.reject(); runCurrent()
        // A later connect turns it on again, for the next call.
        s.runtime.connectWith(connect(telecom = true)); runCurrent()
        s.provider.invite("later"); runCurrent()
        assertTrue(assertIs<RuntimeCall>(s.runtime.currentCall.value).androidTelecom())
    }

    @Test fun aCancelledConnectsTelecomSwitchIsNotKept() = runTest {
        val s = setup(); runCurrent()
        val off = ConnectRequest(
            listOf(ProviderConnect(CallingProvider.AGORA, buildJsonObject { put("user_id", "1001") })), CallingSettings(androidTelecomEnabled = false))
        s.provider.connectGate = CompletableDeferred()
        val connecting = launch { s.runtime.connectWith(off) }; runCurrent()
        s.provider.connectGate = null
        connecting.cancel(); connecting.join(); runCurrent()
        // The connect never ended, so the switch it carried doesn't count.
        s.provider.invite("after"); runCurrent()
        assertTrue(assertIs<RuntimeCall>(s.runtime.currentCall.value).androidTelecom())
    }

    @Test fun theProviderIsToldWhenAnIncomingCallRingsAndNotWhenItIsBusy() = runTest {
        val s = setup(); runCurrent()
        val rings = assertNotNull(s.provider.invite("rings")); runCurrent()
        assertEquals(1, rings.ringingCalls)
        // Another call while that one rings: core turns it away as busy, so it never rings.
        s.provider.answerBusyItself = false
        val busy = assertNotNull(s.provider.invite("busy")); runCurrent()
        assertEquals(0, busy.ringingCalls)
    }

    @Test fun anIncomingCallIsHandedToThePlatformToRingInTheBackground() = runTest {
        val ringing = mutableListOf<String>()
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), incomingAlerts = { com.lokalapps.sdk.calling.internal.ringing.IncomingCallAlerts { ringing += it.callId } })
        val provider = FakeCallingProvider(backgroundScope)
        runtime.register(provider); runCurrent()
        provider.invite("incoming"); runCurrent()
        assertEquals(listOf("incoming"), ringing)
        // A call turned away as busy doesn't ring.
        provider.answerBusyItself = false
        provider.invite("second"); runCurrent()
        assertEquals(listOf("incoming"), ringing)
    }

    @Test fun anOutgoingCallIsHandedToThePlatformOnceTheProviderHasIt() = runTest {
        val handed = mutableListOf<String>()
        val alerts = object : com.lokalapps.sdk.calling.internal.ringing.IncomingCallAlerts {
            override fun ringing(call: CallHandle) {}
            override fun outgoing(call: CallHandle) { handed += call.callId }
        }
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), incomingAlerts = { alerts })
        val provider = FakeCallingProvider(backgroundScope)
        runtime.register(provider); runCurrent()
        // A call that fails before the provider takes it isn't handed over.
        val failed = runtime.call(CallRequest("", CallingProvider.AGORA, buildJsonObject { put("peer", "remote-user") })); runCurrent()
        assertIs<CallStatus.Failed>(failed.state.value.status)
        assertTrue(handed.isEmpty())
        val call = runtime.call(CallRequest("outgoing", CallingProvider.AGORA, buildJsonObject { put("peer", "remote-user") })); runCurrent()
        assertIs<CallStatus.Ongoing>(call.state.value.status)
        assertEquals(listOf("outgoing"), handed)
    }

    @Test fun aCallThatRingsWithNoPlatformRingingIsReportedOnce() = runTest {
        val log = com.lokalapps.sdk.core.testkit.RecordingLogger().also { com.lokalapps.sdk.core.logging.Log.setLogger(it) }
        try {
            val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), incomingAlerts = { null })
            val provider = FakeCallingProvider(backgroundScope)
            runtime.register(provider); runCurrent()
            provider.invite("first"); runCurrent()
            assertNotNull(runtime.currentCall.value).hangup(); runCurrent()
            provider.invite("second"); runCurrent()
            val report = log.entries.single { it.level == com.lokalapps.sdk.core.testkit.RecordingLogger.Level.NON_FATAL }
            assertEquals("core_startup_hook_missing", report.extras["event"])
            assertEquals("ringing", report.extras["check"])
            assertEquals("first", report.extras["call_id"])
            // The call still rings for the app.
            assertEquals("second", runtime.currentCall.value?.callId)
        } finally {
            com.lokalapps.sdk.core.logging.Log.setLogger(null)
        }
    }

    @Test fun nativePresentationIsKnownBeforeIncomingCallIsPublishedAndClearsOnAnswer() = runTest {
        lateinit var runtime: CallingRuntime
        val alerts = com.lokalapps.sdk.calling.internal.ringing.IncomingCallAlerts {
            assertNull(runtime.currentCall.value)
            (it as RuntimeCall).setSystemIncomingCallVisible(true)
        }
        runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), incomingAlerts = { alerts })
        val provider = FakeCallingProvider(backgroundScope)
        runtime.register(provider); runCurrent()
        provider.invite("native"); runCurrent()
        val call = assertNotNull(runtime.currentCall.value)
        assertTrue(call.state.value.systemIncomingCallVisible)
        call.microphone.setMuted(true); runCurrent()
        assertTrue(call.state.value.systemIncomingCallVisible)
        call.accept(); runCurrent()
        assertFalse(call.state.value.systemIncomingCallVisible)
    }

    @Test fun failedNativePresentationReturnsToTheAppAndTerminalCallsCannotBePresented() = runTest {
        val s = setup(); runCurrent()
        s.provider.invite("fallback"); runCurrent()
        val call = assertIs<RuntimeCall>(s.runtime.currentCall.value)
        call.setSystemIncomingCallVisible(true)
        assertTrue(call.state.value.systemIncomingCallVisible)
        call.setSystemIncomingCallVisible(false)
        assertFalse(call.state.value.systemIncomingCallVisible)
        call.reject(); runCurrent()
        call.setSystemIncomingCallVisible(true)
        assertFalse(call.state.value.systemIncomingCallVisible)
    }

    @Test fun answeringOrDecliningARingingCallStopsTheRingtoneAtOnce() = runTest {
        val handled = mutableListOf<String>()
        val alerts = object : com.lokalapps.sdk.calling.internal.ringing.IncomingCallAlerts {
            override fun ringing(call: CallHandle) = Unit
            override fun handled(callId: String) { handled += callId }
        }
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), incomingAlerts = { alerts })
        val provider = FakeCallingProvider(backgroundScope)
        runtime.register(provider); runCurrent()
        provider.invite("answered"); runCurrent()
        assertIs<CommandResult.Accepted>(assertNotNull(runtime.currentCall.value).accept()); runCurrent()
        assertEquals(listOf("answered"), handled)
        // Hanging up a call in progress isn't about its ring.
        assertNotNull(runtime.currentCall.value).hangup(); runCurrent()
        assertEquals(listOf("answered"), handled)
        provider.invite("declined"); runCurrent()
        assertNotNull(runtime.currentCall.value).hangup(); runCurrent()
        assertEquals(listOf("answered", "declined"), handled)
    }

    @Test fun theCallerIsNamedFromMetadataUnlessTheAppSaysOtherwise() {
        val context = CallContext("call", Call(CallingProvider.AGORA, buildJsonObject {}), CallDirection.INCOMING, buildJsonObject { put("caller_name", "Asha") })
        try {
            assertEquals("Asha", com.lokalapps.sdk.calling.internal.ringing.CallerName.of(context))
            LokalCallingSdk.setCallerName { "Expert line: " + it.callId }
            assertEquals("Expert line: call", com.lokalapps.sdk.calling.internal.ringing.CallerName.of(context))
            LokalCallingSdk.setCallerName { error("app bug") }
            assertNull(com.lokalapps.sdk.calling.internal.ringing.CallerName.of(context))
            // The app's null means no name: the caller's unverified metadata isn't used instead.
            LokalCallingSdk.setCallerName { null }
            assertNull(com.lokalapps.sdk.calling.internal.ringing.CallerName.of(context))
        } finally {
            LokalCallingSdk.setCallerName(null)
        }
        assertNull(com.lokalapps.sdk.calling.internal.ringing.CallerName.of(context.copy(metadata = null)))
    }

    @Test fun aBlankCallerNameIsNoName() {
        // An empty name stops Android's call notification from posting, so it's "no name", as null is.
        val context = CallContext("call", Call(CallingProvider.AGORA, buildJsonObject {}), CallDirection.INCOMING, buildJsonObject { put("caller_name", "") })
        try {
            assertNull(com.lokalapps.sdk.calling.internal.ringing.callerOf(context, push = null).name)
            LokalCallingSdk.setCallerName { "  " }
            assertNull(com.lokalapps.sdk.calling.internal.ringing.callerOf(context, push = null).name)
        } finally {
            LokalCallingSdk.setCallerName(null)
        }
    }

    private fun ringPush(id: String, title: String? = null, imageUrl: String? = null) =
        CallPush(CallPushAction.RING, id, CallingProvider.AGORA, expiresAt = Long.MAX_VALUE, title = title, imageUrl = imageUrl).toData()

    @Test fun theCallerComesFromTheRingPushFirstThenTheMetadata() = runTest {
        val s = setup(); runCurrent()
        // No push: the metadata's name, and no photo.
        s.provider.invite("plain", buildJsonObject { put("caller_name", "Asha") }); runCurrent()
        assertEquals(Caller("Asha", null), s.runtime.currentCall.value?.caller?.value)
        s.runtime.currentCall.value?.hangup(); runCurrent()
        // The push came first, as when it wakes the app: its title and photo win over the metadata.
        s.runtime.handlePush(ringPush("pushed", "Asha (backend)", "https://example.com/asha.png")); runCurrent()
        s.provider.invite("pushed", buildJsonObject { put("caller_name", "Asha") }); runCurrent()
        assertEquals(Caller("Asha (backend)", "https://example.com/asha.png"), s.runtime.currentCall.value?.caller?.value)
    }

    @Test fun aRingPushAfterTheCallRangUpdatesTheCaller() = runTest {
        val s = setup(); runCurrent()
        s.provider.invite("late", buildJsonObject { put("caller_name", "Asha") }); runCurrent()
        val call = assertNotNull(s.runtime.currentCall.value)
        // A photo that isn't https is dropped: the phone would fetch it from wherever the push says.
        s.runtime.handlePush(ringPush("late", "Asha (backend)", "http://example.com/asha.png")); runCurrent()
        assertEquals(Caller("Asha (backend)", null), call.caller.value)
        // Another call's push changes nothing here.
        s.runtime.handlePush(ringPush("other", "Someone else")); runCurrent()
        assertEquals(Caller("Asha (backend)", null), call.caller.value)
    }

    @Test fun aCallersPhotoThatIsNotHttpsIsReported() = runTest {
        val log = com.lokalapps.sdk.core.testkit.RecordingLogger().also { com.lokalapps.sdk.core.logging.Log.setLogger(it) }
        try {
            val s = setup(); runCurrent()
            s.provider.invite("plain", buildJsonObject { }, Caller("Asha", "http://example.com/asha.png")); runCurrent()
            assertEquals(Caller("Asha", null), assertNotNull(s.runtime.currentCall.value).caller.value)
            // On Android the test has no platform ringing, which is reported too: look for this report only.
            val report = log.entries.single { it.level == com.lokalapps.sdk.core.testkit.RecordingLogger.Level.NON_FATAL && it.extras["event"] == "caller_image_not_https" }
            assertEquals("invitation", report.extras["from"])
            assertEquals("plain", report.extras["call_id"])
        } finally {
            com.lokalapps.sdk.core.logging.Log.setLogger(null)
        }
    }

    @Test fun theInvitationsCallerComesAfterThePushAndBeforeTheMetadata() = runTest {
        val s = setup(); runCurrent()
        s.provider.invite("invited", buildJsonObject { put("caller_name", "Asha") }, Caller("Asha (call data)", "https://example.com/call-data.png")); runCurrent()
        val call = assertNotNull(s.runtime.currentCall.value)
        assertEquals(Caller("Asha (call data)", "https://example.com/call-data.png"), call.caller.value)
        assertEquals(call.caller.value, assertIs<CallingEvent.IncomingCall>(s.events.last()).caller)
        // The ring push arrives: its name wins, and the invitation's photo stays without one of its own.
        s.runtime.handlePush(ringPush("invited", "Asha (push)")); runCurrent()
        assertEquals(Caller("Asha (push)", "https://example.com/call-data.png"), call.caller.value)
        assertEquals(CallType.AUDIO, call.context.callType)
    }

    @Test fun anOutgoingCallSendsItsTypeAndHowToShowTheCaller() = runTest {
        val s = setup(); runCurrent()
        val request = CallRequest("out", CallingProvider.AGORA, buildJsonObject { put("peer", "p") }, caller = Caller("Me", "https://example.com/me.png"))
        val call = s.runtime.call(request); runCurrent()
        assertEquals(listOf(Caller("Me", "https://example.com/me.png")), s.provider.callers)
        assertEquals(CallType.AUDIO, call.context.callType)
    }

    @Test fun aCallKnowsWhetherThisPhoneMadeItOrReceivedIt() = runTest {
        val s = setup(); runCurrent()
        s.provider.invite("in"); runCurrent()
        val incoming = assertNotNull(s.runtime.currentCall.value)
        assertEquals(CallDirection.INCOMING, incoming.context.direction)
        // Still known once the phase has moved past INCOMING.
        assertIs<CommandResult.Accepted>(incoming.accept()); runCurrent()
        assertEquals(CallPhase.IN_CALL, incoming.phase)
        assertEquals(CallDirection.INCOMING, assertNotNull(s.runtime.currentCall.value).context.direction)
        incoming.hangup(); runCurrent()
        val outgoing = s.runtime.call(CallRequest("out", CallingProvider.AGORA, buildJsonObject {})); runCurrent()
        assertEquals(CallDirection.OUTGOING, outgoing.context.direction)
    }

    @Test fun anOutgoingCallHasNoCaller() = runTest {
        val s = setup(); runCurrent()
        val call = s.runtime.call(CallRequest("out", CallingProvider.AGORA, buildJsonObject {}, buildJsonObject { put("caller_name", "Me") })); runCurrent()
        assertEquals(Caller(), call.caller.value)
    }

    @Test fun invitationBecomesAHandleWithTheProvidersIdentity() = runTest {
        val s = setup(); runCurrent()
        val invitation = assertNotNull(s.provider.invite(callId = "business-id")); runCurrent()
        val event = assertIs<CallingEvent.IncomingCall>(s.events.single())
        assertSame(event.handle, s.runtime.currentCall.value)
        assertEquals("business-id", event.callId)
        assertSame(invitation.context.providerData, event.call.providerData)
        assertEquals(CallPhase.INCOMING, event.handle.phase)
        assertIs<CommandResult.Accepted>(event.handle.accept()); runCurrent()
        assertEquals(1, s.events.count { it is CallingEvent.CallConnected })
        assertIs<CommandResult.Accepted>(event.handle.hangup()); runCurrent()
        assertEquals(CallEndReason.LOCAL_HANGUP, assertIs<CallingEvent.CallEnded>(s.events.last()).reason)
    }

    @Test fun eachInvitationCarriesItsOwnCallId() = runTest {
        val s = setup(); runCurrent()
        s.provider.invite(callId = "first-business-id"); runCurrent()
        s.events.last().handle.reject(); runCurrent()
        s.provider.invite(callId = "second-business-id"); runCurrent()
        assertEquals("second-business-id", s.events.filterIsInstance<CallingEvent.IncomingCall>().last().callId)
    }

    @Test fun invitationCarriesTheCallersMetadataToTheApp() = runTest {
        val s = setup(); runCurrent()
        val sent = buildJsonObject { put("caller", "Asha") }
        assertNotNull(s.provider.invite(callId = "business-id", metadata = sent)); runCurrent()
        val event = assertIs<CallingEvent.IncomingCall>(s.events.single())
        assertEquals(sent, event.metadata)
    }

    @Test fun hangingUpARingingIncomingCallDeclinesIt() = runTest {
        val s = setup(); runCurrent()
        val invitation = assertNotNull(s.provider.invite()); runCurrent()
        val call = assertNotNull(s.runtime.currentCall.value)
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
        assertEquals(RejectReason.DECLINED, invitation.lastRejectReason)
        assertEquals(CallEndReason.DECLINED, assertIs<CallStatus.Ended>(call.status).reason)
    }
}
