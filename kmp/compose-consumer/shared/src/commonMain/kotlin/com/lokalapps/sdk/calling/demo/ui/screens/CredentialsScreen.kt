package com.lokalapps.sdk.calling.demo.ui.screens

import com.lokalapps.sdk.calling.demo.backend.*
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.presentation.*
import com.lokalapps.sdk.calling.demo.ui.components.*
import com.lokalapps.sdk.calling.demo.ui.theme.*

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lokalapps.sdk.calling.CallingOptions

/**
 * The setup for the next connection, drawn from the provider's [fields]: its settings, then its credentials, made
 * here or typed by hand for a manual test.
 */
@Composable
internal fun ColumnScope.ConnectionForm(
    input: SetupInput,
    missingSetup: MissingSetup?,
    steps: List<BackendStep>,
    capabilities: BackendCapabilities,
    onRetry: () -> Unit,
    onCreateUser: (String) -> Unit,
    fields: List<SetupField>,
    setupNote: String,
    manualNote: (userId: String) -> String,
    startOnSpeaker: Boolean,
    configurationError: String?,
    problemWith: (DemoSetup) -> String?,
    onField: (key: String, value: String) -> Unit,
    onManualTokens: (Boolean) -> Unit,
    onRefreshToken: () -> Unit,
    onStartOnSpeaker: (Boolean) -> Unit,
    testRingtone: Boolean,
    onTestRingtone: (Boolean) -> Unit,
    /** The SDK's other app-wide options, which the Inspector's State tab also has. */
    callOptions: CallingOptions,
    onForegroundRinging: (Boolean) -> Unit,
    onEndCallWhenAppClosed: (Boolean) -> Unit,
    onHangUpInNotification: (Boolean) -> Unit,
    tokenLifetime: Int,
    onTokenLifetime: (Int) -> Unit,
    onConnect: (DemoSetup) -> Unit,
    /** The names of the other picked providers, which connect with this one and have no form here. */
    alsoConnects: List<String> = emptyList(),
) {
    val settings = fields.filter { it.kind == SetupField.Kind.SETTING }
    val credentials = fields.filter { it.kind == SetupField.Kind.CREDENTIAL }
    Text(setupNote, color = DemoColors.Muted, fontSize = 13.sp)
    Spacer(Modifier.height(12.dp))
    if (alsoConnects.isNotEmpty()) {
        Surface(color = DemoColors.BlueSoft, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
            Text("Connecting also signs in to ${alsoConnects.joinToString(" and ")}, with tokens the demo makes and its default settings. To edit those instead, pick that provider first on the home screen.",
                Modifier.padding(12.dp), color = DemoColors.Ink, fontSize = 13.sp, lineHeight = 19.sp)
        }
        Spacer(Modifier.height(12.dp))
    }
    // Without the provider's keys, its backend can't make credentials: say how to add them. Typed ones still work.
    missingSetup?.let {
        SetupGuideCard(it.providerName, it.problem, it.guide)
        Spacer(Modifier.height(12.dp))
    }
    if (steps.isNotEmpty()) {
        BackendStepsCard(steps, onRetry = onRetry, onCreateUser = { input.userId?.let(onCreateUser) })
        Spacer(Modifier.height(12.dp))
    }
    settings.forEach { field ->
        FieldInput(field, field.label, input[field.key], readOnly = false) { onField(field.key, it.trim()) }
        Spacer(Modifier.height(12.dp))
    }
    // Only where the provider's credentials can be typed in.
    if (capabilities.manualCredentials) Row(Modifier.fillMaxWidth().switchRow(input.manualCredentials, onManualTokens), verticalAlignment = Alignment.CenterVertically) {
        Text("Enter tokens manually", Modifier.weight(1f), color = DemoColors.Ink)
        Switch(input.manualCredentials, null)
    }
    if (input.manualCredentials) {
        credentials.forEachIndexed { index, field ->
            if (index > 0) Spacer(Modifier.height(8.dp))
            FieldInput(field, field.label, input[field.key], readOnly = false) { onField(field.key, it.trim()) }
        }
        Text(manualNote(input.userId.orEmpty()), Modifier.padding(top = 8.dp), color = DemoColors.Muted, fontSize = 12.sp)
    } else {
        credentials.forEach { field ->
            field.generatedLabel?.let { label -> FieldInput(field, label, input[field.key], readOnly = true) {} }
        }
        if (capabilities.tokenLifetime) {
            Text("Token lasts", Modifier.padding(top = 8.dp, bottom = 4.dp), color = DemoColors.Ink, fontSize = 13.sp)
            LifetimeChips(tokenLifetime, TOKEN_LIFETIMES) { seconds -> seconds?.let(onTokenLifetime) }
            Text("Renewed automatically when the SDK asks for it. Short lifetimes test renewal and expiry.",
                Modifier.padding(top = 4.dp), color = DemoColors.Muted, fontSize = 12.sp)
        }
    }
    OutlinedButton(onClick = onRefreshToken,
        enabled = input.userId != null && settings.all { input[it.key].isNotBlank() } && configurationError == null,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(48.dp), shape = RoundedCornerShape(12.dp)) {
        Text("Refresh token")
    }
    if (input.manualCredentials) Text("Refresh token switches back to automatic generation.",
        Modifier.padding(top = 4.dp), color = DemoColors.Muted, fontSize = 12.sp)
    Spacer(Modifier.height(12.dp))
    Row(Modifier.fillMaxWidth().switchRow(startOnSpeaker, onStartOnSpeaker), verticalAlignment = Alignment.CenterVertically) {
        Text("Start calls on the speaker", Modifier.weight(1f), color = DemoColors.Ink)
        Switch(startOnSpeaker, null)
    }
    Row(Modifier.fillMaxWidth().switchRow(testRingtone, onTestRingtone), verticalAlignment = Alignment.CenterVertically) {
        Text("Ring with a test sound", Modifier.weight(1f), color = DemoColors.Ink)
        Switch(testRingtone, null)
    }
    Text("Off: the phone's ringtone. On: the notification sound on Android, the app's test_ring.caf on iPhone.",
        color = DemoColors.Muted, fontSize = 12.sp)
    Row(Modifier.fillMaxWidth().switchRow(callOptions.foregroundRingingEnabled, onForegroundRinging), verticalAlignment = Alignment.CenterVertically) {
        Text("Ring while app is open", Modifier.weight(1f), color = DemoColors.Ink)
        Switch(callOptions.foregroundRingingEnabled, null)
    }
    Row(Modifier.fillMaxWidth().switchRow(callOptions.endCallWhenAppClosed, onEndCallWhenAppClosed), verticalAlignment = Alignment.CenterVertically) {
        Text("Hang up when the app is closed", Modifier.weight(1f), color = DemoColors.Ink)
        Switch(callOptions.endCallWhenAppClosed, null)
    }
    Row(Modifier.fillMaxWidth().switchRow(callOptions.showHangUpInNotification, onHangUpInNotification), verticalAlignment = Alignment.CenterVertically) {
        Text("Hang up in the call notification", Modifier.weight(1f), color = DemoColors.Ink)
        Switch(callOptions.showHangUpInNotification, null)
    }
    Text("These five are the SDK's app-wide options. They apply from the next call.", color = DemoColors.Muted, fontSize = 12.sp)
    Spacer(Modifier.height(24.dp))
    val setup = input.setup()
    val validation = (if (input.manualCredentials) null else configurationError) ?: setup?.let(problemWith)
    if (validation != null) Text(validation, color = DemoColors.Muted, fontSize = 13.sp)
    Button(onClick = { setup?.let(onConnect) }, enabled = setup != null && validation == null,
        modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(12.dp)) {
        Text("Connect device", fontWeight = FontWeight.Bold)
    }
    Text("To change the exact JSON sent for a test (options, metadata, token answers), open the Inspector's Test data tab. An edited token answer overrides automatic generation until reset.",
        Modifier.padding(top = 12.dp), color = DemoColors.Muted, fontSize = 12.sp, lineHeight = 17.sp)
}

/** One setup field: a single line, or several for long values such as tokens. */
@Composable
private fun FieldInput(field: SetupField, label: String, value: String, readOnly: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, label = { Text(label) }, readOnly = readOnly, modifier = Modifier.fillMaxWidth(),
        singleLine = !field.multiline, minLines = if (field.multiline) 2 else 1, maxLines = if (field.multiline) 3 else 1,
        shape = RoundedCornerShape(12.dp))
}

/**
 * What the provider's backend did for this user, step by step: what a host's real backend would do. A failed step
 * offers Retry; a user the provider needs created offers Create.
 */
@Composable
private fun BackendStepsCard(steps: List<BackendStep>, onRetry: () -> Unit, onCreateUser: () -> Unit) {
    DemoCard {
        Text("Backend steps", color = DemoColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text("What the host's backend does for this user. The demo plays it.", Modifier.padding(top = 2.dp, bottom = 6.dp),
            color = DemoColors.Muted, fontSize = 12.sp)
        steps.forEach { step ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(step.title, color = DemoColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    if (step.detail.isNotEmpty()) Text(step.detail, color = DemoColors.Muted, fontSize = 12.sp)
                }
                when (step.state) {
                    BackendStep.State.ACTION_NEEDED -> TextButton(onCreateUser) { Text("Create") }
                    BackendStep.State.FAILED -> TextButton(onRetry) { Text("Retry") }
                    else -> StatusChip(step.state.label, step.state.tone)
                }
            }
        }
    }
}

private val BackendStep.State.label get() = when (this) {
    BackendStep.State.WAITING -> "waiting"
    BackendStep.State.RUNNING -> "working"
    BackendStep.State.DONE -> "done"
    BackendStep.State.ACTION_NEEDED -> "needed"
    BackendStep.State.FAILED -> "failed"
}

private val BackendStep.State.tone get() = when (this) {
    BackendStep.State.DONE -> Tone.GOOD
    BackendStep.State.RUNNING -> Tone.INFO
    BackendStep.State.FAILED -> Tone.BAD
    BackendStep.State.ACTION_NEEDED -> Tone.WARN
    BackendStep.State.WAITING -> Tone.NEUTRAL
}
