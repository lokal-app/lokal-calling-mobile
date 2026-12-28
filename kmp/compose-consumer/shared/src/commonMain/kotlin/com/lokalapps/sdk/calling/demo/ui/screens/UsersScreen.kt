package com.lokalapps.sdk.calling.demo.ui.screens

import com.lokalapps.sdk.calling.demo.backend.*
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.presentation.Tone
import com.lokalapps.sdk.calling.demo.providers.DemoProviders
import com.lokalapps.sdk.calling.demo.providers.ProviderChoice
import com.lokalapps.sdk.calling.demo.ui.components.*
import com.lokalapps.sdk.calling.demo.ui.theme.*

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ColumnScope.UserSelection(
    providers: List<ProviderChoice>,
    /** The providers this phone signs in to, by ID, in the order picked. The first is the one on screen. */
    picked: List<String>,
    /** The setup guide of the provider on screen, while this build can't use it. */
    missingSetup: MissingSetup?,
    onProvider: (String) -> Unit,
    users: List<DemoUser>,
    /** Each user's status with the provider, or null when the provider needs no users created. */
    statuses: Map<String, UserStatus>?,
    onCreate: (String) -> Unit,
    isAdded: (String) -> Boolean,
    onSelect: (String) -> Unit,
    onAdd: (id: String, name: String) -> String?,
    onRemove: (String) -> Unit,
) {
    // Hidden while the demo has one provider.
    if (providers.size > 1) {
        ProviderPicker(providers, picked, onProvider)
        Spacer(Modifier.height(16.dp))
    }
    missingSetup?.let {
        SetupGuideCard(it.providerName, it.problem, it.guide)
        Spacer(Modifier.height(16.dp))
    }
    users.map { it.id }.forEach { id ->
        // With no provider picked there is nothing to connect to.
        Surface(onClick = { onSelect(id) }, enabled = picked.isNotEmpty(), modifier = Modifier.fillMaxWidth().alpha(if (picked.isEmpty()) 0.45f else 1f), color = androidx.compose.ui.graphics.Color.White,
            shape = RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, DemoColors.Line)) {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Box(Modifier.size(48.dp).background(DemoColors.Navy, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                        Text(letterOf(id), fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = DemoColors.White)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("${userName(id)} · $id", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = DemoColors.Ink)
                        Text("Connect as this user", Modifier.padding(top = 4.dp), color = DemoColors.Muted, fontSize = 13.sp)
                    }
                    if (isAdded(id)) TextButton({ onRemove(id) }) { Text("Remove", color = DemoColors.Muted, fontSize = 13.sp) }
                    Text("›", fontSize = 28.sp, color = DemoColors.Blue)
                }
                // Below the row, lined up with the name, so it has the card's full width whatever buttons the row has.
                statuses?.let { Box(Modifier.padding(start = 64.dp)) { UserStatusLine(it[id]) { onCreate(id) } } }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
    AddUserCard(onAdd, note = picked.firstOrNull()?.let(DemoProviders::byId)?.newUserNote.orEmpty())
    Spacer(Modifier.height(24.dp))
    Surface(color = DemoColors.BlueSoft, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("TRY A CALL", fontWeight = FontWeight.Bold, color = DemoColors.Blue, fontSize = 11.sp, letterSpacing = 1.sp)
            listOf("Choose a different user on each phone", "Review credentials and connect both devices", "Pick your partner in the lobby and call them").forEachIndexed { index, instruction ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${index + 1}", color = DemoColors.Blue, fontWeight = FontWeight.Bold)
                    Text(instruction, color = DemoColors.Ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
                }
            }
        }
    }

}

/** A user's status with the provider: ready, being checked or created, missing, or failed with why. Missing or failed offers Create. */
@Composable
private fun UserStatusLine(status: UserStatus?, onCreate: () -> Unit) {
    val (label, tone) = when (status?.state) {
        null, UserStatus.State.CHECKING -> "checking…" to Tone.NEUTRAL
        UserStatus.State.CREATING -> "creating…" to Tone.INFO
        UserStatus.State.READY -> "ready" to Tone.GOOD
        UserStatus.State.MISSING -> "not created yet" to Tone.WARN
        UserStatus.State.FAILED -> "failed: ${status.detail}" to Tone.BAD
    }
    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.weight(1f, fill = false)) { StatusChip(label, tone) }
        if (status?.state == UserStatus.State.MISSING || status?.state == UserStatus.State.FAILED)
            TextButton(onCreate, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Create", fontSize = 13.sp) }
    }
}

/**
 * The providers this phone signs in to: each chip is on or off, and a call can use any that is on. Each says whether
 * this build can use it. The two phones may pick differently, to test a call on a provider one of them lacks.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderPicker(providers: List<ProviderChoice>, picked: List<String>, onToggle: (String) -> Unit) {
    Surface(color = androidx.compose.ui.graphics.Color.White, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth(),
        border = androidx.compose.foundation.BorderStroke(1.dp, DemoColors.Line)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Providers", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = DemoColors.Ink)
            Text("This phone signs in to each one you pick. A call can use any of them.", color = DemoColors.Muted, fontSize = 13.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                providers.forEach { choice ->
                    FilterChip(choice.id in picked, { onToggle(choice.id) },
                        label = { Text(if (choice.problem == null) choice.name else "${choice.name} · not set up") },
                        leadingIcon = if (choice.id in picked) { { Text("✓", color = DemoColors.Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold) } } else null)
                }
            }
            if (picked.isEmpty()) Text("Pick at least one provider.", color = DemoColors.Red, fontSize = 13.sp)
            providers.filter { it.id in picked }.forEach { choice -> choice.problem?.let { Text("${choice.name}: $it", color = DemoColors.Red, fontSize = 13.sp) } }
            // The form on the next screen is one provider's. Say which, and how to get the other's.
            if (providers.any { it.id in picked.drop(1) && it.problem == null }) providers.firstOrNull { it.id == picked.first() }?.let { first ->
                Text("${first.name} was picked first, so its credentials are the ones you can edit. The others sign in with tokens the demo makes.",
                    color = DemoColors.Muted, fontSize = 12.sp)
            }
        }
    }
}

/** Adds a test user, with the provider's [note] on what it needs. [onAdded] gets the new ID. */
@Composable
internal fun AddUserCard(onAdd: (id: String, name: String) -> String?, note: String = DemoProviders.selected.newUserNote,
    onAdded: (String) -> Unit = {}) {
    var id by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    Surface(color = androidx.compose.ui.graphics.Color.White, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth(),
        border = androidx.compose.foundation.BorderStroke(1.dp, DemoColors.Line)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Add a user", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = DemoColors.Ink)
            Text(note, color = DemoColors.Muted, fontSize = 13.sp)
            OutlinedTextField(id, { id = it; problem = null }, Modifier.fillMaxWidth(), label = { Text("User ID") }, singleLine = true)
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name (optional)") }, singleLine = true)
            problem?.let { Text(it, color = DemoColors.Red, fontSize = 13.sp) }
            DemoButton("Add user", {
                problem = onAdd(id, name)
                if (problem == null) { onAdded(id.trim()); id = ""; name = "" }
            })
        }
    }
}
