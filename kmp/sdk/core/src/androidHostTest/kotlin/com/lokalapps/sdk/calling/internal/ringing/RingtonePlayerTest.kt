package com.lokalapps.sdk.calling.internal.ringing

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal class RingtonePlayerTest {
    @Test
    fun platformCreationAndCleanupAreScheduledAwayFromTheCaller() = runTest {
        val operations = mutableListOf<String>()
        val player = RingtonePlayer(this, StandardTestDispatcher(testScheduler),
            create = { operations += "create"; Any() }, preparePlayer = { _, _, _ -> operations += "prepare" },
            startPlayer = { operations += "start" }, stopPlayer = { operations += "stop" },
            releasePlayer = { operations += "release" }, closeWorker = { operations += "close" }, onFailure = { throw it })
        player.prepare()
        assertTrue(operations.isEmpty(), "No MediaPlayer operation belongs on the caller thread")
        runCurrent()
        assertEquals(listOf("create", "prepare"), operations)
        player.stop()
        assertEquals(listOf("create", "prepare"), operations)
        runCurrent()
        assertEquals(listOf("create", "prepare", "stop", "release", "close"), operations)
    }

    @Test
    fun latePreparedCallbackCannotRestartAStoppedPlayer() = runTest {
        val operations = mutableListOf<String>()
        lateinit var prepared: () -> Unit
        val player = RingtonePlayer(this, StandardTestDispatcher(testScheduler),
            create = { Any() }, preparePlayer = { _, ready, _ -> prepared = ready },
            startPlayer = { operations += "start" }, stopPlayer = { operations += "stop" },
            releasePlayer = { operations += "release" }, closeWorker = { operations += "close" }, onFailure = { throw it })
        player.prepare()
        runCurrent()
        player.stop()
        prepared()
        player.stop()
        runCurrent()
        assertEquals(listOf("stop", "release", "close"), operations)
    }

    @Test
    fun prepareFailureReleasesExactlyOnceAndInvalidStopStillClosesTheWorker() = runTest {
        val operations = mutableListOf<String>()
        val player = RingtonePlayer(this, StandardTestDispatcher(testScheduler),
            create = { Any() }, preparePlayer = { _, _, _ -> throw IllegalArgumentException("bad URI") },
            startPlayer = {}, stopPlayer = { throw IllegalStateException("preparing") },
            releasePlayer = { operations += "release" }, closeWorker = { operations += "close" }, onFailure = { operations += "failure" })
        player.prepare()
        runCurrent()
        player.stop()
        runCurrent()
        assertEquals(listOf("failure", "release", "close"), operations)
    }

    @Test
    fun stopBeforePreparationDoesNotCreateAPlayer() = runTest {
        val operations = mutableListOf<String>()
        val player = RingtonePlayer(this, StandardTestDispatcher(testScheduler),
            create = { operations += "create"; Any() }, preparePlayer = { _, _, _ -> },
            startPlayer = {}, stopPlayer = {}, releasePlayer = {}, closeWorker = { operations += "close" }, onFailure = { throw it })
        player.stop()
        player.prepare()
        runCurrent()
        assertEquals(listOf("close"), operations)
    }

    @Test
    fun blockedReleaseDoesNotBlockTheCallerAndAllPlatformWorkUsesOneWorkerThread() = runBlocking {
        val preparedPlayer = CountDownLatch(1)
        val releaseEntered = CountDownLatch(1)
        val unblockRelease = CountDownLatch(1)
        val operationThreads = mutableListOf<Long>()
        val callerThread = Thread.currentThread().id
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { worker ->
            val player = RingtonePlayer(this, worker,
                create = { operationThreads += Thread.currentThread().id; Any() },
                preparePlayer = { _, _, _ -> operationThreads += Thread.currentThread().id; preparedPlayer.countDown() }, startPlayer = {},
                stopPlayer = { operationThreads += Thread.currentThread().id },
                releasePlayer = { operationThreads += Thread.currentThread().id; releaseEntered.countDown(); check(unblockRelease.await(5, TimeUnit.SECONDS)) },
                closeWorker = {}, onFailure = { throw it })
            try {
                player.prepare()
                assertTrue(preparedPlayer.await(2, TimeUnit.SECONDS))
                player.stop()
                assertTrue(releaseEntered.await(2, TimeUnit.SECONDS))
                assertTrue(operationThreads.none { it == callerThread })
                assertEquals(1, operationThreads.distinct().size)
            } finally {
                unblockRelease.countDown()
            }
        }
    }
}
