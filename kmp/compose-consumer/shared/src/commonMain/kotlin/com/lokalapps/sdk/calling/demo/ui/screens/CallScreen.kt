package com.lokalapps.sdk.calling.demo.ui.screens

import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.sdk.*
import com.lokalapps.sdk.calling.demo.ui.components.*
import com.lokalapps.sdk.calling.demo.ui.theme.*

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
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

/** The lobby: who this phone calls, and the call button. A call itself shows on [ActiveCallScreen]. */
@Composable
internal fun CallPanel(state: CallState, connection: ProviderConnection, userId: String, peer: String, users: List<DemoUser>,
    onPartner: (String) -> Unit, onAddUser: (id: String, name: String) -> String?, onCall: () -> Unit) {
    DemoCard {
        SectionHeading("Your test partner", "Call them from here. The other phone connects as this user.")
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).background(DemoColors.Navy, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                Text(letterOf(peer), color = DemoColors.White, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
            }
            Column(Modifier.padding(start = 12.dp)) {
                Text("${userName(peer)} · $peer", color = DemoColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(when {
                    connection.ready -> "Ready to call"
                    connection.connecting -> "Reconnecting: a call waits for it"
                    else -> "Waiting for the connection"
                }, color = DemoColors.Muted, fontSize = 12.sp)
            }
        }
        PartnerPicker(users.filter { it.id != userId }, peer, onPartner, onAddUser)
        Spacer(Modifier.height(16.dp))
        // While reconnecting too: the SDK holds the call in PREPARING until the connection is back.
        DemoButton("Start audio call", onCall, enabled = (connection.ready || connection.connecting) && state.status !is CallStatus.Ongoing)
    }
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
