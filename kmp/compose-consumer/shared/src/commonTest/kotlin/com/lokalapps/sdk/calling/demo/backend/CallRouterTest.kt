package com.lokalapps.sdk.calling.demo.backend

import com.lokalapps.sdk.calling.CallEndReason
import com.lokalapps.sdk.calling.CallPhase
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.CallingError
import com.lokalapps.sdk.calling.CallingErrorCode
import com.lokalapps.sdk.calling.CallingProvider
import kotlin.test.*

class CallRouterTest {
    private fun failed(code: CallingErrorCode = CallingErrorCode.PROVIDER_FAILURE) = CallStatus.Failed(CallingError(code, "Failed."))
    private fun finished(callId: String, status: CallStatus = failed(), connected: Boolean = false) = FinishedCall(callId, connected, status)

    @Test fun onlyOneProviderTakesEveryCall() {
        val router = CallRouter(CallRouting.Only(CallingProvider.STREAM))
        assertEquals(CallingProvider.STREAM, router.newCall("a"))
        assertEquals(CallingProvider.STREAM, router.newCall("b"))
        // No backup unless it's on.
        assertNull(router.backupCall(finished("a"), "a-2"))
    }

    @Test fun aSplitSendsItsPercentOfCallsToAgora() {
        var roll = 0
        val router = CallRouter(CallRouting.Split(agoraPercent = 30)) { roll }
        roll = 0; assertEquals(CallingProvider.AGORA, router.newCall("a"))
        roll = 29; assertEquals(CallingProvider.AGORA, router.newCall("b"))
        roll = 30; assertEquals(CallingProvider.STREAM, router.newCall("c"))
        roll = 99; assertEquals(CallingProvider.STREAM, router.newCall("d"))
    }

    @Test fun aSplitOfNoneOrAllSendsEveryCallOneWay() {
        var roll = 0
        val router = CallRouter(CallRouting.Split(agoraPercent = 0)) { roll }
        assertEquals(CallingProvider.STREAM, router.newCall("a"))
        router.routing = CallRouting.Split(agoraPercent = 100)
        roll = 99; assertEquals(CallingProvider.AGORA, router.newCall("b"))
    }

    @Test fun aSplitCallOverAHundredRollsIsCloseToItsPercent() {
        var next = 0
        val router = CallRouter(CallRouting.Split(agoraPercent = 30)) { next++ }
        val onAgora = (0 until 100).count { router.newCall("call-$it") == CallingProvider.AGORA }
        assertEquals(30, onAgora)
    }

    @Test fun aRoutingSaysWhatItDoesInAFewWords() {
        assertEquals("stream only", CallRouting.Only(CallingProvider.STREAM).label)
        assertEquals("split: 30% agora, 70% stream", CallRouting.Split(30).label)
    }

    @Test fun aCallThatFailsOnItsProviderIsMadeAgainOnTheOther() {
        val router = CallRouter(CallRouting.Only(CallingProvider.AGORA), backup = true)
        assertEquals(CallingProvider.AGORA, router.newCall("first"))
        assertEquals(CallingProvider.STREAM, router.backupCall(finished("first"), "backup"))
        // The other way round.
        router.routing = CallRouting.Only(CallingProvider.STREAM)
        assertEquals(CallingProvider.STREAM, router.newCall("second"))
        assertEquals(CallingProvider.AGORA, router.backupCall(finished("second", failed(CallingErrorCode.CONNECTION_LOST)), "backup-2"))
    }

    @Test fun aCallTheProviderCouldNotDeliverGetsABackup() {
        val router = CallRouter(CallRouting.Only(CallingProvider.AGORA), backup = true)
        router.newCall("first")
        assertEquals(CallingProvider.STREAM, router.backupCall(finished("first", CallStatus.Ended(CallEndReason.UNREACHABLE)), "backup"))
    }

    @Test fun aBackupCallGetsNoBackupOfItsOwn() {
        val router = CallRouter(CallRouting.Only(CallingProvider.AGORA), backup = true)
        router.newCall("first")
        router.backupCall(finished("first"), "backup")
        assertNull(router.backupCall(finished("backup"), "backup-2"))
    }

    @Test fun aBackupCallNeedsANewCallId() {
        val router = CallRouter(CallRouting.Only(CallingProvider.AGORA), backup = true)
        router.newCall("first")
        assertFailsWith<IllegalArgumentException> { router.backupCall(finished("first"), "first") }
    }

    @Test fun whatAPersonDidGetsNoBackup() {
        val router = CallRouter(CallRouting.Only(CallingProvider.AGORA), backup = true)
        val reasons = listOf(CallEndReason.DECLINED, CallEndReason.BUSY, CallEndReason.NO_ANSWER, CallEndReason.CANCELLED,
            CallEndReason.LOCAL_HANGUP, CallEndReason.REMOTE_HANGUP, CallEndReason.REFUSED)
        reasons.forEach { reason ->
            router.newCall("call-$reason")
            assertNull(router.backupCall(finished("call-$reason", CallStatus.Ended(reason)), "backup-$reason"), "$reason")
        }
    }

    @Test fun aFailureOfThePhoneItselfGetsNoBackup() {
        val router = CallRouter(CallRouting.Only(CallingProvider.AGORA), backup = true)
        val codes = listOf(CallingErrorCode.PERMISSION_REQUIRED, CallingErrorCode.INVALID_CONFIGURATION, CallingErrorCode.PROVIDER_BUSY,
            CallingErrorCode.INVALID_STATE, CallingErrorCode.DISPOSED)
        codes.forEach { code ->
            router.newCall("call-$code")
            assertNull(router.backupCall(finished("call-$code", failed(code)), "backup-$code"), "$code")
        }
    }

    @Test fun aCallThatConnectedGetsNoBackup() {
        val router = CallRouter(CallRouting.Only(CallingProvider.AGORA), backup = true)
        router.newCall("first")
        assertNull(router.backupCall(finished("first", failed(CallingErrorCode.CONNECTION_LOST), connected = true), "backup"))
    }

    @Test fun aCallThisBackendDidNotMakeGetsNoBackup() {
        val router = CallRouter(CallRouting.Only(CallingProvider.AGORA), backup = true)
        assertNull(router.backupCall(finished("incoming"), "backup"))
        // Nor one still going on.
        router.newCall("first")
        assertNull(router.backupCall(finished("first", CallStatus.Ongoing(CallPhase.OUTGOING)), "backup"))
    }
}
