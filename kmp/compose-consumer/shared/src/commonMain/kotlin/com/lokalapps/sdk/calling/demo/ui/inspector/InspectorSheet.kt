package com.lokalapps.sdk.calling.demo.ui.inspector

import com.lokalapps.sdk.calling.demo.timeline.*
import com.lokalapps.sdk.calling.demo.ui.components.*
import com.lokalapps.sdk.calling.demo.presentation.Tone
import com.lokalapps.sdk.calling.demo.ui.theme.*

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The developer's view of everything the demo saw. Closed, it peeks the newest entry under the call screen;
 * open, it shows the whole timeline. The call controls above it keep working either way.
 */
@Composable
internal fun InspectorSheet(
    entries: List<TimelineEntry>,
    currentCallId: String?,
    open: Boolean,
    onToggle: () -> Unit,
    onClear: () -> Unit,
    bottomInset: Dp,
    /** The State and Test data tabs' content. */
    statePanel: @Composable (Modifier) -> Unit,
    testDataPanel: @Composable (Modifier) -> Unit,
) {
    var tab by remember { mutableStateOf(InspectorTab.TIMELINE) }
    // At most 90% of the screen, so the header (who, and the call timer) stays in view above it.
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f)) {
        InspectorPeek(entries, open, onToggle)
        Tabs(tab) { tab = it }
        when (tab) {
            InspectorTab.TIMELINE -> TimelinePanel(entries, currentCallId, onClear, bottomInset, Modifier.weight(1f))
            InspectorTab.STATE -> statePanel(Modifier.weight(1f))
            InspectorTab.TEST_DATA -> testDataPanel(Modifier.weight(1f))
        }
    }
}

internal enum class InspectorTab(val label: String) { TIMELINE("Timeline"), STATE("State"), TEST_DATA("Test data") }

/** Text tabs with a blue underline under the chosen one, over a thin line. */
@Composable
private fun Tabs(selected: InspectorTab, onSelect: (InspectorTab) -> Unit) {
    Column {
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            InspectorTab.entries.forEach { tab ->
                val chosen = tab == selected
                Column(Modifier.width(IntrinsicSize.Max).clickable { onSelect(tab) }.padding(top = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(tab.label, color = if (chosen) DemoColors.Blue else DemoColors.Muted, fontSize = 14.sp,
                        fontWeight = if (chosen) FontWeight.Bold else FontWeight.Medium)
                    Box(Modifier.padding(top = 8.dp).height(2.dp).fillMaxWidth().background(if (chosen) DemoColors.Blue else Color.Transparent))
                }
            }
        }
        HorizontalDivider(color = DemoColors.Line)
    }
}

/** One line: how many entries there are, and the newest. Tapping it opens or closes the sheet. */
@Composable
private fun InspectorPeek(entries: List<TimelineEntry>, open: Boolean, onToggle: () -> Unit) {
    val latest = entries.lastOrNull()
    Row(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("Inspector", color = DemoColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(" · ${entries.size} entries", color = DemoColors.Muted, fontSize = 12.sp)
                // Shown on the closed sheet too, so a non-fatal isn't missed.
                val nonFatals = entries.count { it.nonFatal }
                if (nonFatals > 0) Text(" · ${nonFatalsLabel(nonFatals)}", color = DemoColors.Red, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            if (latest == null) Text("Nothing recorded yet.", Modifier.padding(top = 3.dp), color = DemoColors.Muted, fontSize = 12.sp)
            else Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(latest.kind.label, color = latest.tone.foreground, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text("${latest.title} · ${latest.summary}", Modifier.padding(start = 6.dp), color = DemoColors.Body,
                    fontFamily = FontFamily.Monospace, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(if (open) "Close" else "Open", Modifier.padding(start = 12.dp), color = DemoColors.Blue, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

/** Which entries the timeline shows. */
internal enum class TimelineFilter(val label: String) {
    ALL("All"), EVENTS("Events"), COMMANDS("Commands"), LOGS("Logs"), TOKENS("Tokens"), BACKEND("Backend"), STATE("State"), THIS_CALL("This call"),
    /** What went wrong: a rejected command, a failed call or job, an error log. */
    ERRORS("Errors"),
    /** What the SDK asks the app to report to its error service. */
    NON_FATALS("Non-fatals");

    fun keeps(entry: TimelineEntry, callId: String?) = when (this) {
        ALL -> true
        EVENTS -> entry.kind == EntryKind.EVENT
        COMMANDS -> entry.kind == EntryKind.COMMAND
        LOGS -> entry.kind == EntryKind.LOG
        TOKENS -> entry.kind == EntryKind.TOKEN
        BACKEND -> entry.kind == EntryKind.BACKEND
        STATE -> entry.kind == EntryKind.STATE
        THIS_CALL -> callId != null && entry.callId == callId
        ERRORS -> entry.tone == Tone.BAD
        NON_FATALS -> entry.nonFatal
    }
}

private fun nonFatalsLabel(count: Int) = if (count == 1) "1 non-fatal" else "$count non-fatals"

/** Newest first, grouped by call, with filters, Copy all and Clear. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimelinePanel(entries: List<TimelineEntry>, currentCallId: String?, onClear: () -> Unit,
    bottomInset: Dp, modifier: Modifier) {
    var filter by remember { mutableStateOf(TimelineFilter.ALL) }
    // Expanded summaries and raw data, by entry ID.
    val opened = remember { mutableStateMapOf<Long, Boolean>() }
    // The provider's own lines, such as Stream's: about a thousand a call, so hidden until asked for.
    var withVendor by remember { mutableStateOf(false) }
    val vendorEntries by DemoTimeline.vendorEntries.collectAsState()
    val all = if (withVendor) (entries + vendorEntries).sortedBy { it.id } else entries
    val shown = all.asReversed().filter { filter.keeps(it, currentCallId) }
    val nonFatals = all.count { it.nonFatal }
    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp + bottomInset)) {
        item(key = "heading") {
            SectionHeading("Timeline", "Newest first · times in UTC · the last ${DemoTimeline.LIMIT} are kept, and Stream's last ${DemoTimeline.VENDOR_LIMIT}.", trailing = {
                Row {
                    CopyAction("Copy all") { all.asText() }
                    TextButton(onClick = { onClear(); opened.clear() }) {
                        Text("Clear", color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            })
        }
        item(key = "filters") {
            FlowRow(Modifier.padding(top = 10.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                TimelineFilter.entries.filter { it != TimelineFilter.THIS_CALL || currentCallId != null }.forEach {
                    // Red, with a count, once there is one.
                    if (it == TimelineFilter.NON_FATALS && nonFatals > 0) FilterPill("${it.label} · $nonFatals", it == filter, alert = true) { filter = it }
                    else FilterPill(it.label, it == filter) { filter = it }
                }
                FilterPill("Stream's own · ${vendorEntries.size}", withVendor) { withVendor = !withVendor }
            }
        }
        if (shown.isEmpty()) item(key = "empty") {
            Text(if (entries.isEmpty()) "Nothing recorded yet. Connect to see the SDK at work." else "No entries match this filter.",
                Modifier.padding(top = 12.dp), color = DemoColors.Muted, fontSize = 13.sp)
        }
        shown.forEachIndexed { index, entry ->
            // A header wherever a run of entries for one call starts.
            if (entry.callId != null && entry.callId != shown.getOrNull(index - 1)?.callId) {
                item(key = "call-${entry.id}") { CallGroupHeader(entry.callId) }
            }
            item(key = entry.id) {
                EntryRow(entry, opened[entry.id] == true) { opened[entry.id] = opened[entry.id] != true }
            }
        }
    }
}

@Composable
private fun FilterPill(label: String, selected: Boolean, alert: Boolean = false, onClick: () -> Unit) {
    val strong = if (alert) DemoColors.Red else DemoColors.Blue
    val soft = if (alert) DemoColors.RedSoft else DemoColors.BlueSoft
    Surface(onClick = onClick, color = if (selected) strong else soft, shape = RoundedCornerShape(99.dp)) {
        Text(label, Modifier.padding(horizontal = 12.dp, vertical = 7.dp), color = if (selected) DemoColors.White else strong,
            fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun CallGroupHeader(callId: String) {
    Surface(Modifier.fillMaxWidth().padding(top = 12.dp), color = Color(0xFFF1F4F9), shape = RoundedCornerShape(8.dp)) {
        Text("Call $callId", Modifier.padding(horizontal = 10.dp, vertical = 6.dp), color = DemoColors.Body,
            fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

/** One entry, in the Payment demo's stream-row style: title and kind, time, summary, and raw data on demand. */
@Composable
private fun EntryRow(entry: TimelineEntry, expanded: Boolean, onToggle: () -> Unit) {
    var summaryOverflows by remember(entry.summary) { mutableStateOf(false) }
    // A non-fatal is a red card with a filled label, so it can't be read past.
    val card = if (!entry.nonFatal) Modifier else Modifier.padding(top = 10.dp).clip(RoundedCornerShape(10.dp))
        .background(DemoColors.RedSoft).border(1.dp, DemoColors.Red, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp)
    Column(Modifier.fillMaxWidth().then(card).padding(top = 10.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Text(entry.title, Modifier.weight(1f), color = if (entry.tone == Tone.BAD) DemoColors.Red else DemoColors.Ink,
                fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
            if (entry.nonFatal) Text("NON-FATAL", Modifier.padding(start = 12.dp).clip(RoundedCornerShape(99.dp)).background(DemoColors.Red)
                .padding(horizontal = 8.dp, vertical = 3.dp), color = DemoColors.White, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
            else Text(entry.kind.label, Modifier.padding(start = 12.dp), color = entry.tone.foreground, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        Text(entry.time, Modifier.padding(top = 2.dp), color = DemoColors.Muted, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
        SelectionContainer {
            Text(entry.summary, Modifier.padding(top = 4.dp), color = DemoColors.Body, fontFamily = FontFamily.Monospace,
                fontSize = 11.sp, lineHeight = 16.sp, maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) summaryOverflows = it.hasVisualOverflow })
        }
        val raw = entry.raw
        if (raw != null || summaryOverflows || expanded) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onToggle, contentPadding = PaddingValues(end = 12.dp)) {
                    val label = if (raw != null) {
                        if (expanded) "Hide raw" else "Show raw"
                    } else {
                        if (expanded) "Show less" else "Show more"
                    }
                    Text(label, color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                CopyAction {
                    if (entry.kind == EntryKind.LOG) listOf(entry).asText() else raw ?: entry.summary
                }
            }
            if (expanded && raw != null) CodeBlock(raw)
        }
        if (entry.nonFatal) Spacer(Modifier.height(10.dp)) else HorizontalDivider(Modifier.padding(top = 10.dp), color = DemoColors.Line)
    }
}
