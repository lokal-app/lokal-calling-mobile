package com.lokalapps.sdk.calling.demo.smoke

import com.lokalapps.sdk.calling.demo.controller.CallController
import com.lokalapps.sdk.calling.demo.*
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.sdk.*

import com.lokalapps.sdk.calling.CallHandle
import com.lokalapps.sdk.calling.CallPhase
import com.lokalapps.sdk.calling.CallState
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.CallingErrorCode
import com.lokalapps.sdk.calling.ProviderOutcome
import com.lokalapps.sdk.calling.LokalCallingSdk
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Test E10, started only by Debug host launch arguments. Never an SDK feature.
 * The caller (1001) shuts the SDK down mid-call, connects again and calls again at once.
 * The callee (1002) answers both calls as fast as it can.
 * Each line shows the time since the caller's shutdown, or since the callee's first call ended.
 */
internal class ShutdownTestRunner(private val controller: CallController, private val demoScope: CoroutineScope) {
    private var mark: TimeMark? = null

    fun start(config: DemoSetup): Job {
        return demoScope.launch {
            fun report(step: String) = println("CALLING_SMOKE ${config.userId} E10 $step" + (mark?.let { " +${it.elapsedNow().inWholeMilliseconds}ms" } ?: ""))
            try {
                withTimeout(90_000) {
                    controller.connect(config)
                    controller.connection.first { it.ready || it.error != null }.also { connection -> connection.error?.let { error(it.code.name) } }
                    report("READY")
                    if (config.userId == "1001") caller(config, ::report) else callee(::report)
                }
            } catch (e: TimeoutCancellationException) { report("FAIL_TIMEOUT"); controller.disconnect() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { report("FAIL_${e.message}"); controller.disconnect() }
        }
    }

    private suspend fun caller(config: DemoSetup, report: (String) -> Unit) {
        delay(2_000); controller.call()
        val first = inCall(nextCall(null))
        report("AUDIO_CONNECTED")
        delay(1_000)
        // Directly, not dispose(): that would also stop the demo.
        val shutDownAt = TimeSource.Monotonic.markNow()
        mark = shutDownAt
        controller.shutdownSdk()
        report("SHUTDOWN")
        demoScope.launch { report("FIRST_CALL_${outcome(first.state.first { it.status.over })}") }
        // shutdown() works in the background: wait until it has closed the connection, so the connect below is a new one.
        controller.connection.first { !it.ready }
        report("CLOSED")
        // The old session is still cleaning up: connect says PROVIDER_BUSY until it's done.
        var tries = 0
        while (true) {
            tries++
            val result = controller.connectOnce(config)
            if (result == ProviderOutcome.Online) break
            val code = (result as? ProviderOutcome.Failed)?.error?.code
            check(code == CallingErrorCode.PROVIDER_BUSY && shutDownAt.elapsedNow().inWholeMilliseconds < 10_000) { "CONNECT_$code" }
            delay(50)
        }
        controller.connection.first { it.ready || it.error != null }.also { connection -> connection.error?.let { error(it.code.name) } }
        report("RECONNECTED tries=$tries")
        controller.call()
        val second = nextCall(first.callId)
        report("CALLING_AGAIN")
        inCall(second)
        report("AUDIO_CONNECTED_AGAIN")
        delay(3_000); controller.hangup()
        val end = second.state.first { it.status.over }
        check(end.status is CallStatus.Ended) { outcome(end) }
        check(controller.connection.value.ready)
        report("PASS")
        controller.disconnect()
    }

    private suspend fun callee(report: (String) -> Unit) {
        var previous: String? = null
        for (n in 1..2) {
            val call = nextCall(previous)
            previous = call.callId
            call.state.first { (it.status as? CallStatus.Ongoing)?.phase == CallPhase.INCOMING || it.status.over }
                .also { check(it.status is CallStatus.Ongoing) { outcome(it) } }
            report("INVITATION_${n}_RECEIVED")
            controller.accept()
            inCall(call)
            report("AUDIO_CONNECTED_$n")
            val end = call.state.first { it.status.over }
            if (n == 1) mark = TimeSource.Monotonic.markNow()
            report("CALL_${n}_${outcome(end)}")
        }
        check(controller.connection.value.ready)
        report("PASS")
        controller.disconnect()
    }

    /** The current call once it's a new one, other than [previous]. */
    private suspend fun nextCall(previous: String?): CallHandle =
        LokalCallingSdk.currentCall.filterNotNull().first { it.callId != previous }

    private suspend fun inCall(call: CallHandle): CallHandle {
        call.state.first { (it.status as? CallStatus.Ongoing)?.phase == CallPhase.IN_CALL || it.status.over }
            .also { check(it.status is CallStatus.Ongoing) { outcome(it) } }
        return call
    }

    private fun outcome(state: CallState): String = when (val status = state.status) {
        is CallStatus.Ended -> "ENDED_${status.reason.name}"
        is CallStatus.Failed -> "FAILED_${status.error.code.name}"
        is CallStatus.Ongoing -> status.phase.name
        else -> status.toString()
    }

    private val CallStatus.over get() = this is CallStatus.Ended || this is CallStatus.Failed
}
