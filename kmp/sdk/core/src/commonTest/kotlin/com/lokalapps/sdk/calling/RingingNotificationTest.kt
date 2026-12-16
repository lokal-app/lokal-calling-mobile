package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.ringing.ringingNotification
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
internal class RingingNotificationTest {
    @Test fun hidesBeforeAnObsoletePhotoDownloadCanFinish() = runTest {
        val visible = MutableStateFlow(true)
        val release = CompletableDeferred<Unit>()
        val shown = mutableListOf<String>()
        var hidden = false
        val job = backgroundScope.launch {
            ringingNotification(visible, flow {
                emit("name")
                withContext(NonCancellable) { release.await() }
                emit("obsolete photo")
            }, show = { shown += it }, hide = { hidden = true })
        }
        try {
            runCurrent()
            assertEquals(listOf("name"), shown)
            visible.value = false
            runCurrent()
            assertTrue(hidden, "Hiding must not wait for cancelled photo work")
        } finally {
            release.complete(Unit)
            runCurrent()
            job.cancel()
        }
        assertEquals(listOf("name"), shown)
    }

    @Test fun cancellingNotificationTrackingRemovesThePostedNotification() = runTest {
        var hidden = false
        val job = backgroundScope.launch {
            ringingNotification(MutableStateFlow(true), MutableStateFlow("caller"), show = {}, hide = { hidden = true })
        }
        runCurrent()
        job.cancel()
        runCurrent()
        assertTrue(hidden)
    }
}
