package com.lokalapps.sdk.calling.demo.ui.inspector

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lokalapps.sdk.calling.CallStepMode
import com.lokalapps.sdk.calling.demo.controller.CallController
import com.lokalapps.sdk.calling.demo.controller.samplesText
import com.lokalapps.sdk.calling.demo.controller.SAMPLE_LIMITS
import com.lokalapps.sdk.calling.demo.controller.STEP_DELAYS
import com.lokalapps.sdk.calling.demo.controller.StepReply
import com.lokalapps.sdk.calling.demo.controller.UploadReply
import com.lokalapps.sdk.calling.demo.ui.components.DemoCard
import com.lokalapps.sdk.calling.demo.ui.components.switchRow
import com.lokalapps.sdk.calling.demo.ui.theme.DemoColors

@Composable
private fun CardTitle(title: String, about: String) {
    Text(title, color = DemoColors.Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    Text(about, Modifier.padding(top = 4.dp), color = DemoColors.Muted, fontSize = 12.sp, lineHeight = 17.sp)
}

@Composable
private fun SwitchRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp).switchRow(on, onChange), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = DemoColors.Ink, fontSize = 13.sp)
        Switch(on, null)
    }
}

@Composable
private fun Label(text: String) = Text(text, Modifier.padding(top = 10.dp), color = DemoColors.Body, fontSize = 13.sp)

/** The SDK's app-wide call options, set with `LokalCallingSdk.configure`. They are saved, and apply from the next call. */
@Composable
internal fun CallOptionsCard(controller: CallController) {
    val options by controller.callOptions.collectAsState()
    val onSpeaker by controller.startOnSpeaker.collectAsState()
    val ringtone by controller.ringtone.collectAsState()
    DemoCard {
        CardTitle("Call options", "The SDK's app-wide options, set with LokalCallingSdk.configure { }. They apply from the next call. The credentials screen has the same five.")
        SwitchRow("Start calls on the speaker", onSpeaker, controller::setStartOnSpeaker)
        SwitchRow("Ring with a test sound", ringtone != null, controller::setTestRingtone)
        SwitchRow("Ring while app is open", options.foregroundRingingEnabled, controller::setForegroundRinging)
        SwitchRow("Hang up when the app is closed", options.endCallWhenAppClosed, controller::setEndCallWhenAppClosed)
        SwitchRow("Hang up in the call notification", options.showHangUpInNotification, controller::setHangUpInNotification)
    }
}

/** The app's call step handler and the backend's `call_step_mode`, to test how an accepted call is checked. */
@Composable
internal fun AcceptCheckCard(controller: CallController, onReconnect: () -> Unit) {
    val choice by controller.acceptCheck.choice.collectAsState()
    val set = controller.acceptCheck::set
    DemoCard {
        CardTitle("Accept check", "The app's call step handler, and the backend's call_step_mode. Parallel: the call is answered at once and checked alongside. " +
            "Sequential: it's answered only after go.")
        SwitchRow("Set a call step handler", choice.handler) { set(choice.copy(handler = it)) }
        Label("Backend's call_step_mode (applies from the next connect)")
        ChipRow(CallStepMode.entries.map { it.code to (it == choice.mode) }) { set(choice.copy(mode = CallStepMode.entries[it])) }
        Text("Reconnect to apply the mode", Modifier.padding(top = 6.dp).clickable(role = Role.Button, onClick = onReconnect).padding(vertical = 6.dp), color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Label("An accept is answered")
        ChipRow(StepReply.entries.map { it.label to (it == choice.reply) }) { set(choice.copy(reply = StepReply.entries[it])) }
        Label("After (the SDK waits 10 s at most)")
        ChipRow(STEP_DELAYS.map { "$it s" to (it == choice.delaySeconds) }) { set(choice.copy(delaySeconds = STEP_DELAYS[it])) }
    }
}

/** The app's call summary uploader, to test how a finished call's summary reaches the backend. */
@Composable
internal fun SummaryUploadCard(controller: CallController) {
    val choice by controller.summaryUpload.choice.collectAsState()
    val tries by controller.summaryUpload.tries.collectAsState()
    val set = controller.summaryUpload::set
    DemoCard {
        CardTitle("Call summary upload", "The app's call summary uploader. The SDK keeps each finished call's summary and gives it to the uploader " +
            "until it is sent: after each call, after a connect, and when the uploader is set. The demo has no backend, so it answers as chosen here.")
        SwitchRow("Set a call summary uploader", choice.uploader) { set(choice.copy(uploader = it)) }
        Label("Backend's call_summary_max_samples (from the next connect)")
        ChipRow(SAMPLE_LIMITS.map { (if (it == 0) "None" else "$it") to (it == choice.samples) }) { set(choice.copy(samples = SAMPLE_LIMITS[it])) }
        Label("An upload is answered")
        ChipRow(UploadReply.entries.map { it.label to (it == choice.reply) }) { set(choice.copy(reply = UploadReply.entries[it])) }
        Label("Latest tries, newest first")
        if (tries.isEmpty()) Text("None yet", color = DemoColors.Muted, fontSize = 12.sp)
        tries.forEach { Text("${it.reply.label} · call ${it.callId} · user_id ${it.userId ?: "none"} · ${it.samplesText()}", color = DemoColors.Ink, fontSize = 12.sp, lineHeight = 17.sp) }
    }
}
