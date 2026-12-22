package com.lokalapps.sdk.calling.demo.ui.screens

import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.presentation.*
import com.lokalapps.sdk.calling.demo.providers.DemoProviders
import com.lokalapps.sdk.calling.demo.ui.components.*
import com.lokalapps.sdk.calling.demo.ui.theme.*

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lokalapps.sdk.calling.AudioDevice
import com.lokalapps.sdk.calling.AudioRoute
import com.lokalapps.sdk.calling.CallContext
import com.lokalapps.sdk.calling.CallDirection
import com.lokalapps.sdk.calling.CallPhase
import com.lokalapps.sdk.calling.CallState
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.Caller

/** What the call screen's buttons do. */
internal class CallActions(
    val mute: () -> Unit,
    val speaker: () -> Unit,
    val selectAudioRoute: (AudioRoute) -> Unit,
    val accept: () -> Unit,
    val reject: () -> Unit,
    val hangup: () -> Unit,
    val endAsBackend: () -> Unit,
)

/**
 * The call, full screen, like a phone's: who, the call's status, and round buttons. Shown from the moment a call
 * starts or rings until it ends. The labels match the lobby's old buttons, which the tests tap by text.
 */
@Composable
internal fun ActiveCallScreen(state: CallState, call: CallContext?, caller: Caller, partner: String, actions: CallActions, onBack: () -> Unit) {
    // The call's own peer: an incoming call may come from someone other than the chosen partner.
    val peer = call?.call?.let { DemoProviders.of(it.provider)?.peerOf(it.providerData) } ?: partner
    // Only an incoming call has a caller from the SDK (the ring push's name and photo, else the metadata's name).
    val incoming = call?.direction == CallDirection.INCOMING
    val phase = (state.status as? CallStatus.Ongoing)?.phase
    val seconds = rememberCallSeconds(state)
    BoxWithConstraints(Modifier.fillMaxSize().background(DemoColors.Navy).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        // At least the screen's height, so the parts spread out; taller in a short landscape screen, so it scrolls.
        Column(Modifier.fillMaxWidth().heightIn(min = maxHeight).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack, contentPadding = PaddingValues(end = 12.dp)) {
                    Text("‹ Back", color = DemoColors.OnNavy, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.weight(1f))
                Text("Lokal Calling SDK", color = DemoColors.OnNavyMuted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            Column(Modifier.padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(letterOf(peer), caller.imageUrl.takeIf { incoming })
                Text(caller.name.takeIf { incoming } ?: userName(peer), Modifier.padding(top = 20.dp), color = DemoColors.White,
                    fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
                Text(phase?.let { phaseText(it, seconds, state.peer, state.onHold) } ?: "Call ended",
                    Modifier.padding(top = 8.dp), color = DemoColors.OnNavy, fontSize = 16.sp, textAlign = TextAlign.Center)
                if (phase != null && state.microphoneMuted) Text("Microphone muted", Modifier.padding(top = 6.dp), color = Color(0xFFFFD58A), fontSize = 14.sp)
                call?.let {
                    Text("${if (incoming) "incoming" else "outgoing"} call ${it.callId}", Modifier.padding(top = 12.dp), color = DemoColors.OnNavyMuted,
                        fontFamily = FontFamily.Monospace, fontSize = 11.sp, textAlign = TextAlign.Center)
                }
            }
            Column(Modifier.padding(bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                // Mute and speaker work from ringing on, so they show for every phase but PREPARING.
                if (phase != null && phase != CallPhase.PREPARING) {
                    Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
                        RoundButton(if (state.microphoneMuted) "Unmute" else "Mute", if (state.microphoneMuted) CallIcons.MicOff else CallIcons.Mic,
                            actions.mute, on = state.microphoneMuted)
                        AudioButton(state, actions)
                    }
                    Spacer(Modifier.height(32.dp))
                }
                when (phase) {
                    null -> Unit
                    CallPhase.INCOMING -> Row(horizontalArrangement = Arrangement.spacedBy(72.dp)) {
                        RoundButton("Decline", CallIcons.CallEnd, actions.reject, color = DemoColors.Red, size = 72.dp)
                        RoundButton("Accept call", CallIcons.Call, actions.accept, color = AnswerGreen, size = 72.dp)
                    }
                    else -> {
                        val ringing = phase == CallPhase.PREPARING || phase == CallPhase.OUTGOING
                        RoundButton(if (ringing) "Cancel call" else "End call", CallIcons.CallEnd, actions.hangup, color = DemoColors.Red, size = 72.dp)
                    }
                }
                // Plays the backend, for providers whose backend can end a call. Shown while the call rings too, but not
                // while it is being created: the provider has no call yet for the backend to end.
                if (phase != null && phase != CallPhase.PREPARING && DemoProviders.selected.backend.capabilities.endsCalls) {
                    TextButton(onClick = actions.endAsBackend, Modifier.padding(top = 12.dp)) {
                        Text("End as backend", color = DemoColors.OnNavy, fontSize = 14.sp)
                    }
                }
            }
        }
    }
}

private val AnswerGreen = Color(0xFF1E9E5A)

/** The other person's photo once it's downloaded, else their letter. */
@Composable
private fun Avatar(letter: String, photoUrl: String?) {
    val photo = rememberRemoteImage(photoUrl)
    Box(Modifier.size(120.dp).clip(CircleShape).background(DemoColors.NavyRaised), contentAlignment = Alignment.Center) {
        if (photo != null) Image(photo, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(letter, color = DemoColors.White, fontSize = 48.sp, fontWeight = FontWeight.ExtraBold)
    }
}

/**
 * A round button with its label under it. The whole of it is the button, so a tap on the label works too (the tests
 * tap by text). [on] lights it up, for a switch that's on. A disabled one is dimmed.
 */
@Composable
private fun RoundButton(label: String, icon: ImageVector, onClick: () -> Unit, color: Color = DemoColors.NavyRaised, size: Dp = 64.dp, on: Boolean = false,
    enabled: Boolean = true) {
    Column(Modifier.alpha(if (enabled) 1f else 0.4f).clip(RoundedCornerShape(16.dp)).clickable(enabled, role = Role.Button, onClick = onClick).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(size).clip(CircleShape).background(if (on) DemoColors.White else color), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, Modifier.size(size * 0.45f), tint = if (on) DemoColors.Navy else DemoColors.White)
        }
        Text(label, Modifier.padding(top = 8.dp), color = DemoColors.OnNavy, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * Like a phone call: with two choices (the earpiece and the speaker), a speaker switch. With more, a button showing
 * where the sound plays, which opens the list with the current one ticked. With one, nothing to choose.
 */
@Composable
private fun AudioButton(state: CallState, actions: CallActions) {
    when (state.audioDevices.size) {
        0, 1 -> return RoundButton(state.audioDevices.firstOrNull()?.let(::deviceLabel) ?: "Sound", CallIcons.Speaker, {}, enabled = false)
        2 -> {
            val speaker = state.audioRoute == AudioRoute.SPEAKER
            return RoundButton(if (speaker) "Speaker on" else "Speaker off", CallIcons.Speaker, actions.speaker, on = speaker)
        }
    }
    var open by remember { mutableStateOf(false) }
    val playing = state.audioDevices.firstOrNull { it.route == state.audioRoute }
    Box {
        RoundButton("Audio: ${playing?.let(::deviceLabel) ?: "…"} ▾", CallIcons.Speaker, { open = true }, on = state.audioRoute != AudioRoute.EARPIECE)
        DropdownMenu(open, { open = false }) {
            state.audioDevices.forEach { device ->
                val ticked = device.route == state.audioRoute
                DropdownMenuItem(
                    text = { Text((if (ticked) "✓ " else "    ") + deviceLabel(device), fontWeight = if (ticked) FontWeight.Bold else FontWeight.Normal) },
                    onClick = { open = false; actions.selectAudioRoute(device.route) },
                )
            }
        }
    }
}

private fun deviceLabel(device: AudioDevice) = when (device.route) {
    AudioRoute.EARPIECE -> "Phone"
    AudioRoute.SPEAKER -> "Speaker"
    else -> device.name ?: device.route.label.replaceFirstChar { it.uppercase() }
}
