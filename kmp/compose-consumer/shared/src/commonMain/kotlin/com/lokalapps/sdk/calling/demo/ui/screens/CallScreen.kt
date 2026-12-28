package com.lokalapps.sdk.calling.demo.ui.screens

import com.lokalapps.sdk.calling.CallingProvider
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.providers.ProviderStatus
import com.lokalapps.sdk.calling.demo.sdk.*
import com.lokalapps.sdk.calling.demo.ui.components.*
import com.lokalapps.sdk.calling.demo.ui.theme.*

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lokalapps.sdk.calling.CallState
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.ProviderConnection

/**
 * The lobby: who this phone calls, and a call button for each provider it signed in to. With two providers, also the
 * backend's backup call and its own pick. A call itself shows on [ActiveCallScreen].
 */
@Composable
internal fun CallPanel(state: CallState, providers: List<ProviderStatus>, userId: String, peer: String, users: List<DemoUser>,
    onPartner: (String) -> Unit, onAddUser: (id: String, name: String) -> String?,
    backup: Boolean, onBackup: (Boolean) -> Unit, splitPercent: Int, onSplitPercent: (Int) -> Unit,
    onCall: (CallingProvider) -> Unit, onBackendPicks: () -> Unit) {
    // One call at a time, whatever its provider.
    val free = state.status !is CallStatus.Ongoing
    DemoCard {
        SectionHeading("Your test partner", "Call them from here. The other phone connects as this user.")
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).background(DemoColors.Navy, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                Text(letterOf(peer), color = DemoColors.White, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
            }
            Column(Modifier.padding(start = 12.dp)) {
                Text("${userName(peer)} · $peer", color = DemoColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(when {
                    providers.any { it.connection.ready } -> "Ready to call"
                    providers.any { it.connection.connecting } -> "Reconnecting: a call waits for it"
                    else -> "Waiting for the connection"
                }, color = DemoColors.Muted, fontSize = 12.sp)
            }
        }
        PartnerPicker(users.filter { it.id != userId }, peer, onPartner, onAddUser)
        Spacer(Modifier.height(16.dp))
        // A button stays on while its provider is offline: that call is how a failure, and its backup, is tested.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            providers.forEach { row ->
                Column(Modifier.weight(1f)) {
                    DemoButton(if (providers.size > 1) "Call on ${row.name}" else "Start audio call", { onCall(row.provider) }, enabled = free)
                    Text(providerStatusText(row), Modifier.padding(top = 6.dp, start = 2.dp),
                        color = if (row.connection.ready) DemoColors.Green else if (row.connection.connecting) DemoColors.Muted else DemoColors.Red,
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (providers.size > 1) {
            HorizontalDivider(Modifier.padding(top = 16.dp), color = DemoColors.Line)
            Row(Modifier.fillMaxWidth().padding(top = 12.dp).switchRow(backup, onBackup), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Backup call", color = DemoColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text("If a call fails on its provider, the backend calls again on the other.", color = DemoColors.Muted, fontSize = 12.sp, lineHeight = 17.sp)
                }
                Switch(backup, null)
            }
            HorizontalDivider(Modifier.padding(top = 12.dp), color = DemoColors.Line)
            Text("Or let the backend pick the provider, as in an A/B test. The SDK never picks.", Modifier.padding(top = 12.dp), color = DemoColors.Muted, fontSize = 12.sp, lineHeight = 17.sp)
            Chips(SPLIT_PERCENTS.map { "$it% Agora" to (it == splitPercent) }) { onSplitPercent(SPLIT_PERCENTS[it]) }
            Spacer(Modifier.height(8.dp))
            DemoButton("Let the backend pick", onBackendPicks, style = ButtonStyle.SECONDARY, enabled = free)
        }
    }
}

/** The shares of calls a split can give Agora, in percent. Stream gets the rest. */
internal val SPLIT_PERCENTS = listOf(10, 30, 50, 70, 90)

@Composable
private fun Chips(chips: List<Pair<String, Boolean>>, onClick: (Int) -> Unit) {
    Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        chips.forEachIndexed { index, (label, selected) ->
            FilterChip(selected = selected, onClick = { onClick(index) }, label = { Text(label, fontSize = 12.sp) })
        }
    }
}

/** A provider's login in a few words, with why it's down if it failed. */
internal fun providerStatusText(row: ProviderStatus): String = when {
    row.connection.ready -> "connected"
    row.connection.connecting -> row.connection.state.name.lowercase()
    row.connection.error != null -> "offline · ${row.connection.error?.code}"
    row.problem != null -> "not set up in this build"
    else -> "offline"
}

/** The other users, to choose who this phone calls, and a new one to add as the partner. */
@Composable
private fun PartnerPicker(others: List<DemoUser>, peer: String, onPartner: (String) -> Unit, onAddUser: (id: String, name: String) -> String?) {
    var adding by remember { mutableStateOf(false) }
    Row(Modifier.padding(top = 12.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        others.forEach { user ->
            FilterChip(selected = user.id == peer, onClick = { onPartner(user.id) }, label = { Text("${user.name} · ${user.id}", fontSize = 12.sp) })
        }
        FilterChip(selected = adding, onClick = { adding = !adding }, label = { Text("+ New user", fontSize = 12.sp) })
    }
    if (adding) {
        Spacer(Modifier.height(12.dp))
        AddUserCard(onAddUser) { id -> onPartner(id); adding = false }
    }
}
