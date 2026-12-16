package com.lokalapps.sdk.calling

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class CallLinksTest {
    private var ongoing: CallHandle? = null
    private val links = CallLinks { ongoing }

    @Test fun aLinkThatCameBeforeAnyoneListenedComesOnce() = runTest {
        val call = Handle("pushed")
        ongoing = call
        // The push started the app: the link comes before the app collects, even twice.
        links.linked()
        links.linked()
        val shown = mutableListOf<CallHandle>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { links.opened.toList(shown) }
        assertEquals(listOf<CallHandle>(call), shown)
    }

    @Test fun eachLaterLinkComesWhileTheAppListens() = runTest {
        val shown = mutableListOf<CallHandle>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { links.opened.toList(shown) }
        val first = Handle("first")
        ongoing = first
        links.linked()
        val second = Handle("second")
        ongoing = second
        links.linked()
        assertEquals(listOf<CallHandle>(first, second), shown)
    }

    @Test fun aLinkTakenByACollectorCancelledBeforeItGotItComesAgain() = runTest {
        val call = Handle("pushed")
        ongoing = call
        val first = mutableListOf<CallHandle>()
        val collector = backgroundScope.launch { links.opened.toList(first) }
        runCurrent()
        // The link reaches the waiting collector, which is cancelled before it runs: React Native's listener went at once.
        links.linked()
        collector.cancel(); runCurrent()
        assertEquals(emptyList(), first)
        val shown = mutableListOf<CallHandle>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { links.opened.toList(shown) }
        assertEquals(listOf<CallHandle>(call), shown)
    }

    @Test fun aLinkWithNoCallGoingOnShowsNothing() = runTest {
        links.linked()
        // The call ended before the app collected.
        val shown = mutableListOf<CallHandle>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { links.opened.toList(shown) }
        assertEquals(emptyList(), shown)
    }

    private class Handle(id: String) : CallHandle {
        override val context = CallContext(id, Call(CallingProvider.AGORA, JsonObject(emptyMap())), CallDirection.INCOMING)
        override val state = MutableStateFlow(CallState(CallStatus.Ongoing(CallPhase.INCOMING)))
        override val microphone = object : CallMicrophone {
            override suspend fun setMuted(muted: Boolean) = CommandResult.Accepted
            override suspend fun toggle() = CommandResult.Accepted
        }
        override val audio = object : CallAudio {
            override suspend fun select(route: AudioRoute) = CommandResult.Accepted
        }
        override suspend fun accept() = CommandResult.Accepted
        override suspend fun reject() = CommandResult.Accepted
        override suspend fun hangup() = CommandResult.Accepted
    }
}
