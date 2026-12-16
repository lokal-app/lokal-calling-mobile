package com.lokalapps.sdk.calling.demo.smoke

import com.lokalapps.sdk.calling.demo.controller.CallController
import com.lokalapps.sdk.calling.demo.*
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.sdk.*

import com.lokalapps.sdk.calling.AudioRoute
import com.lokalapps.sdk.calling.CallPhase
import com.lokalapps.sdk.calling.CallStatus
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** Debug-only host entry points opt into this demo helper. */
internal class DeviceSmokeTestRunner(private val controller: CallController, private val demoScope: CoroutineScope) {
    /** Opt-in device validation driven only by Debug host launch arguments. Never an SDK feature. */
    fun start(config: DemoSetup): Job {
        return demoScope.launch {
            fun report(step: String) = println("CALLING_SMOKE ${config.userId} $step")
            try {
                withTimeout(45_000) {
                    controller.connect(config)
                    controller.connection.first { it.ready || it.error != null }.also { connection -> connection.error?.let { error(it.code.name) } }
                    report("READY")
                    if (config.userId == "1001") { delay(2_000); controller.call() }
                    else {
                        controller.state.first { (it.status as? CallStatus.Ongoing)?.phase == CallPhase.INCOMING || it.status is CallStatus.Failed }.also { check(it.status !is CallStatus.Failed) { (it.status as CallStatus.Failed).error.code.name } }
                        report("INVITATION_RECEIVED")
                        controller.accept()
                    }
                    controller.state.first { (it.status as? CallStatus.Ongoing)?.phase == CallPhase.IN_CALL || it.status is CallStatus.Failed }.also { check(it.status !is CallStatus.Failed) { (it.status as CallStatus.Failed).error.code.name } }
                    report("AUDIO_CONNECTED")
                    if (config.userId == "1001") {
                        // Each step waits for the state it asked for; the test's own timeout ends a wait that never comes.
                        controller.mute(); controller.state.first { it.microphoneMuted }
                        report("MUTED")
                        controller.mute(); controller.state.first { !it.microphoneMuted }
                        // The button switches between the speaker and the other choice, so it's pressed only on the speaker.
                        if (controller.state.value.audioRoute == AudioRoute.SPEAKER) controller.speaker()
                        controller.state.first { it.audioRoute != AudioRoute.SPEAKER }
                        report("UNMUTED_SPEAKER_OFF")
                        controller.speaker(); delay(3_000); controller.hangup()
                    }
                    controller.state.first { it.status is CallStatus.Ended || it.status is CallStatus.Failed }.also { check(it.status is CallStatus.Ended) { (it.status as CallStatus.Failed).error.code.name } }
                    check(controller.connection.value.ready)
                    report("PASS")
                    controller.disconnect()
                }
            } catch (e: TimeoutCancellationException) { report("FAIL_TIMEOUT"); controller.disconnect() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { report("FAIL_${e.message}"); controller.disconnect() }
        }
    }
}
