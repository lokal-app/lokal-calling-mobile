package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.agora.media.CallStats
import com.lokalapps.sdk.calling.*

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class AgoraCallStoreTest {
    private fun context(id: String) = ProviderCallContext(id, buildJsonObject { })

    private fun TestScope.store(): Pair<AgoraCallStore, MutableList<ProviderCall>> {
        // The handler only gives new calls somewhere to send commands; these tests send none.
        val handler = AgoraCallingHandler({ error("no session in these tests") }, backgroundScope)
        val store = AgoraCallStore { context, state -> AgoraProviderCall(context, state, handler) }
        val invited = mutableListOf<ProviderCall>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { store.incomingCalls.collect { invited += it } }
        return store to invited
    }

    @Test fun aRingingSnapshotAdmitsOneInvitationThenUpdatesIt() = runTest {
        val (store, invited) = store()
        store.route(SessionCallState.Ongoing(context("in"), CallPhase.INCOMING))
        store.route(SessionCallState.Ongoing(context("in"), CallPhase.INCOMING, microphoneMuted = true))
        runCurrent()
        val call = invited.single()
        assertEquals(ProviderCallState.Ongoing(CallPhase.INCOMING, microphoneMuted = true), call.state.value)
    }

    @Test fun aBufferedSnapshotNeverAdmitsAnInvitation() = runTest {
        val (store, invited) = store()
        store.route(SessionCallState.Ongoing(context("in"), CallPhase.INCOMING), current = false)
        runCurrent()
        assertTrue(invited.isEmpty())
    }

    @Test fun anOutcomeFinishesTheCallOnceAndALaterSnapshotCannotReviveIt() = runTest {
        val (store, invited) = store()
        store.route(SessionCallState.Ongoing(context("in"), CallPhase.INCOMING))
        runCurrent()
        val call = invited.single()
        store.route(SessionCallState.Ended(context("in"), CallEndReason.DECLINED), current = false)
        assertEquals(ProviderCallState.Ended(CallEndReason.DECLINED), call.state.value)
        store.route(SessionCallState.Ongoing(context("in"), CallPhase.IN_CALL))
        assertEquals(ProviderCallState.Ended(CallEndReason.DECLINED), call.state.value)
    }

    @Test fun onlyTheRegisteredAttemptIsWantedAndFinishingAReplacedOneLeavesTheNewOne() = runTest {
        val (store, _) = store()
        val handler = AgoraCallingHandler({ error("no session in these tests") }, backgroundScope)
        val first = AgoraProviderCall(context("out"), ProviderCallState.Ongoing(CallPhase.PREPARING), handler)
        val second = AgoraProviderCall(context("out"), ProviderCallState.Ongoing(CallPhase.PREPARING), handler)
        store.register(first)
        assertTrue(store.isWanted(first))
        store.register(second)
        assertFalse(store.isWanted(first))
        store.finish(first, ProviderCallState.Ended(CallEndReason.CANCELLED))
        assertTrue(store.isWanted(second))
        store.finish(second, ProviderCallState.Ended(CallEndReason.CANCELLED))
        assertFalse(store.isWanted(second))
    }

    @Test fun endingPendingCallsSkipsAttemptsTheSessionAlreadyPublished() = runTest {
        val (store, _) = store()
        val handler = AgoraCallingHandler({ error("no session in these tests") }, backgroundScope)
        val pending = AgoraProviderCall(context("pending"), ProviderCallState.Ongoing(CallPhase.PREPARING), handler)
        val published = AgoraProviderCall(context("published"), ProviderCallState.Ongoing(CallPhase.PREPARING), handler)
        store.register(pending); store.register(published)
        store.route(SessionCallState.Ongoing(context("published"), CallPhase.OUTGOING))
        store.endPending(CallEndReason.DISPOSED)
        assertEquals(ProviderCallState.Ended(CallEndReason.DISPOSED), pending.state.value)
        assertEquals(ProviderCallState.Ongoing(CallPhase.OUTGOING), published.state.value)
    }

    @Test fun anInvitationIsPublishedFromTheStart() = runTest {
        val (store, invited) = store()
        store.route(SessionCallState.Ongoing(context("in"), CallPhase.INCOMING)); runCurrent()
        // Agora's session already has this call, so a hang-up at once must reach the session, not stop a setup.
        assertTrue(assertIs<AgoraProviderCall>(invited.single()).published)
    }

    @Test fun aFinishedCallHasItsNumbersBeforeItsLastState() = runTest {
        val (store, invited) = store()
        store.route(SessionCallState.Ongoing(context("in"), CallPhase.INCOMING)); runCurrent()
        val call = invited.single()
        val seen = mutableListOf<CallQuality?>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            call.state.collect { if (it is ProviderCallState.Ended) seen += call.quality }
        }
        val quality = CallQuality(remoteAudioReceived = true)
        store.route(SessionCallState.Ended(context("in"), CallEndReason.REMOTE_HANGUP, 3, CallStats(quality, null)))
        runCurrent()
        assertEquals(listOf<CallQuality?>(quality), seen)
        assertNull(call.providerStats)
    }
}
