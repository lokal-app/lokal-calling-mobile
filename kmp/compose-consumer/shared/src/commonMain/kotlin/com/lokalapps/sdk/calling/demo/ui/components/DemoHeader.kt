package com.lokalapps.sdk.calling.demo.ui.components

import com.lokalapps.sdk.calling.demo.presentation.Tone
import com.lokalapps.sdk.calling.demo.ui.theme.*

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lokalapps.sdk.calling.*

/** A number with its label, shown in a row under the header title. */
internal data class HeaderMetric(val value: String, val label: String)

/**
 * The navy header at the top of every screen, as in the Payment demo. It runs under the status bar.
 * [avatar] shows a letter beside the title (the other person, during a call). [detail] is a line of monospace, such as a call ID.
 */
@Composable
internal fun DemoHeader(
    title: String,
    subtitle: String,
    onBack: (() -> Unit)? = null,
    backLabel: String = "Back",
    avatar: String? = null,
    /** A photo for the avatar, shown once it's downloaded; [avatar]'s letter until then. */
    avatarUrl: String? = null,
    detail: String? = null,
    metrics: List<HeaderMetric> = emptyList(),
) {
    Column(Modifier.fillMaxWidth().background(DemoColors.Navy).windowInsetsPadding(WindowInsets.statusBars)
        .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 20.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) TextButton(onClick = onBack, contentPadding = PaddingValues(end = 12.dp)) {
                Text("‹ $backLabel", color = DemoColors.OnNavy, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            Text("Lokal Calling SDK", Modifier.weight(1f), color = DemoColors.OnNavyMuted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Surface(color = DemoColors.NavyRaised, shape = RoundedCornerShape(99.dp)) {
                Text("CMP demo", Modifier.padding(horizontal = 10.dp, vertical = 5.dp), color = DemoColors.OnNavy,
                    fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (avatar != null) {
                val photo = rememberRemoteImage(avatarUrl)
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)).background(DemoColors.NavyRaised), contentAlignment = Alignment.Center) {
                    if (photo != null) Image(photo, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else Text(avatar, color = DemoColors.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                }
                Spacer(Modifier.width(14.dp))
            }
            Column {
                Text(title, color = DemoColors.White, fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.ExtraBold)
                Text(subtitle, Modifier.padding(top = 4.dp), color = DemoColors.OnNavyMuted, fontSize = 14.sp, lineHeight = 20.sp)
            }
        }
        detail?.let {
            Text(it, Modifier.padding(top = 10.dp), color = DemoColors.OnNavyMuted, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        }
        if (metrics.isNotEmpty()) Row(Modifier.padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            metrics.forEachIndexed { index, metric ->
                if (index > 0) Box(Modifier.padding(horizontal = 18.dp).width(1.dp).height(30.dp).background(DemoColors.NavyLine))
                Column {
                    Text(metric.value, color = DemoColors.White, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                    Text(metric.label, Modifier.padding(top = 2.dp), color = DemoColors.OnNavyMuted, fontSize = 12.sp)
                }
            }
        }
    }
}

/** The status strip under the header: connection, call, microphone and audio route, each as a word and a colour. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StatusChips(connection: ProviderConnection, state: CallState, startOnSpeaker: Boolean) {
    val ongoing = state.status as? CallStatus.Ongoing
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when (connection.state) {
            ConnectionState.CONNECTED -> StatusChip("connected", Tone.GOOD)
            ConnectionState.CONNECTING -> StatusChip("connecting", Tone.WARN)
            ConnectionState.RECONNECTING -> StatusChip("reconnecting", Tone.WARN)
            ConnectionState.DISCONNECTED, ConnectionState.CLOSED -> connection.error
                ?.let { StatusChip("offline · ${it.code}", Tone.BAD) } ?: StatusChip("offline", Tone.NEUTRAL)
        }
        when (val status = state.status) {
            CallStatus.Idle -> StatusChip("no call", Tone.NEUTRAL)
            is CallStatus.Ongoing -> StatusChip(status.phase.name, if (status.phase == CallPhase.RECONNECTING) Tone.WARN else Tone.INFO)
            is CallStatus.Ended -> StatusChip("ended · ${status.reason}", Tone.NEUTRAL)
            is CallStatus.Failed -> StatusChip("failed · ${status.error.code}", Tone.BAD)
        }
        if (ongoing != null) {
            if (state.onHold) StatusChip("on hold · phone call", Tone.WARN)
            if (state.peer == PeerStatus.ON_HOLD) StatusChip("they're on hold", Tone.WARN)
            StatusChip(if (state.microphoneMuted) "muted" else "mic on", if (state.microphoneMuted) Tone.WARN else Tone.INFO)
            StatusChip("sound · ${state.audioRoute.label}", Tone.INFO)
        } else StatusChip(if (startOnSpeaker) "starts on speaker" else "starts on earpiece", Tone.NEUTRAL)
    }
}

/** A route as the demo writes it, for example "bluetooth" or "wired headset". */
internal val AudioRoute.label get() = name.lowercase().replace('_', ' ')
