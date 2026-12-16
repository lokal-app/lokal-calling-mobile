package com.lokalapps.sdk.calling.demo.ui.components

import com.lokalapps.sdk.calling.demo.ui.theme.*

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The shortest and longest token lifetimes the demo makes, in minutes. */
private val MINUTES = 1..1440

/**
 * Token lifetime choices: [presets] (seconds to label, null seconds meaning "as the first token") and Custom,
 * which takes whole minutes. [selected] is in seconds.
 */
@Composable
internal fun LifetimeChips(selected: Int?, presets: List<Pair<Int?, String>>, onSelect: (Int?) -> Unit) {
    val custom = presets.none { it.first == selected }
    var editing by remember { mutableStateOf(false) }
    var minutes by remember(selected) { mutableStateOf(if (custom) selected?.div(60)?.toString().orEmpty() else "") }
    Column {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            presets.forEach { (seconds, label) ->
                FilterChip(selected = !editing && seconds == selected, onClick = { editing = false; onSelect(seconds) },
                    label = { Text(label, fontSize = 12.sp) })
            }
            FilterChip(selected = editing || custom, onClick = { editing = true },
                label = { Text(if (custom && !editing) "${(selected ?: 0) / 60} min" else "Custom", fontSize = 12.sp) })
        }
        if (editing) {
            val value = minutes.toIntOrNull()
            OutlinedTextField(minutes, { text -> minutes = text.filter(Char::isDigit).take(4) }, Modifier.fillMaxWidth().padding(top = 8.dp),
                label = { Text("Minutes (${MINUTES.first}–${MINUTES.last})") }, singleLine = true, shape = RoundedCornerShape(12.dp),
                isError = minutes.isNotEmpty() && value !in MINUTES, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            DemoButton(if (minutes.isEmpty()) "Use" else "Use $minutes min", { if (value != null) { onSelect(value * 60); editing = false } },
                enabled = value != null && value in MINUTES, modifier = Modifier.padding(top = 8.dp))
        }
    }
}
