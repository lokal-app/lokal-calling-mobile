package com.lokalapps.sdk.calling.demo.ui.screens

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lokalapps.sdk.calling.CallQuality
import com.lokalapps.sdk.calling.CallQualityNote
import com.lokalapps.sdk.calling.LokalCallingSdk
import com.lokalapps.sdk.calling.NetworkQuality
import com.lokalapps.sdk.calling.demo.presentation.*
import com.lokalapps.sdk.calling.demo.ui.theme.DemoColors

private val GoodDot = Color(0xFF2ECC8A)
private val FairDot = Color(0xFFFFC14D)
private val PoorDot = Color(0xFFFF6B5E)
private val LineBlue = Color(0xFF7FB0FF)
private val LineGreen = Color(0xFF5DCAA5)
private val LineCoral = Color(0xFFF0997B)
private val LineAmber = Color(0xFFFFD58A)

private fun dotColor(grade: NetworkQuality?) = when (grade) {
    NetworkQuality.EXCELLENT -> GoodDot
    NetworkQuality.GOOD -> FairDot
    NetworkQuality.POOR -> PoorDot
    null -> DemoColors.OnNavyMuted
}

/**
 * The call right now, from `LokalCallingSdk.liveCallQuality`: a dot for the network, the delay and the loss. A tap
 * opens the sheet. Not shown until the provider measured something. [trouble] says what is wrong with the
 * connection, as while reconnecting: it takes the place of the numbers, which are stale then.
 */
@Composable
internal fun LiveStatsPill(trouble: String?, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val quality by LokalCallingSdk.liveCallQuality.collectAsState()
    val now = quality ?: return
    val parts = if (trouble != null) emptyList() else listOfNotNull(
        now.roundTripMillis?.let { "${it.latest.rounded()} ms" },
        now.downlinkLossPercent?.let { "${it.latest.rounded()}% loss" },
    )
    Row(
        modifier.clip(RoundedCornerShape(50)).background(DemoColors.NavyRaised).clickable(role = Role.Button, onClick = onOpen)
            .semantics { contentDescription = "Live stats" }.padding(horizontal = 14.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (trouble != null) PoorDot else dotColor(now.networkQuality)))
        Text(trouble ?: gradeText(now.networkQuality), color = DemoColors.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        parts.forEach { Text(it, color = DemoColors.OnNavy, fontSize = 13.sp, maxLines = 1) }
        Text("▾", color = DemoColors.OnNavyMuted, fontSize = 12.sp)
    }
}

/**
 * The last minutes of the call, over the bottom of the call screen: who is speaking, and graphs of the delay, the
 * loss and the bitrate. Pressing a graph shows every graph's value at that moment. [scrub] is where the finger
 * is, from 0 (the start of the chosen range) to 1 (now), and null when nothing is pressed.
 */
@Composable
internal fun LiveStatsSheet(provider: String, trouble: String?, scrub: Float?, onScrub: (Float?) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val quality by LokalCallingSdk.liveCallQuality.collectAsState()
    val all by LiveStats.points.collectAsState()
    var range by remember { mutableStateOf(LiveRange.ONE) }
    val points = all.lastOrNull()?.let { last -> all.filter { last.atMillis - it.atMillis <= range.millis } } ?: all
    val shown = scrub?.let { pointAt(points, it, range.millis) } ?: points.lastOrNull()
    // A stored point tells its own grade, even when it has none.
    val grade = if (shown != null) shown.grade else quality?.networkQuality
    Column(
        // It scrolls, so a short screen can still reach the lower rows.
        modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(DemoColors.NavyRaised)
            .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // While a graph is pressed the header tells that moment, not now.
            val now = trouble.takeIf { scrub == null }
            Box(Modifier.size(10.dp).clip(CircleShape).background(if (now != null) PoorDot else dotColor(grade)))
            Text(now ?: "${gradeText(grade)} network", Modifier.padding(start = 8.dp).weight(1f),
                color = DemoColors.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(if (scrub != null && shown != null) agoText(points, shown) else provider, color = DemoColors.OnNavyMuted, fontSize = 12.sp)
            Text("Close", Modifier.padding(start = 12.dp).clickable(role = Role.Button, onClick = onClose).padding(4.dp),
                color = DemoColors.OnNavy, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        TalkShare(quality, shown)
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Showing the last", color = DemoColors.OnNavyMuted, fontSize = 12.sp)
            LiveRange.entries.forEach { choice ->
                Text(choice.label,
                    Modifier.clip(RoundedCornerShape(50)).background(if (choice == range) LineBlue.copy(alpha = 0.3f) else DemoColors.Navy)
                        .clickable(role = Role.Button) { range = choice; onScrub(null) }.padding(horizontal = 10.dp, vertical = 4.dp),
                    color = if (choice == range) DemoColors.White else DemoColors.OnNavyMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
        Graph("Delay", points, range.millis, scrub, onScrub, listOf(Series(LineBlue, "to the server") { it.delayMillis }),
            shown?.delayMillis?.let { "${it.rounded()} ms" })
        Graph("Loss", points, range.millis, scrub, onScrub, listOf(Series(LineCoral, "sending") { it.lossSending }, Series(LineAmber, if (CallQualityNote.RECEIVE_LOSS_INCLUDES_SENDER in quality?.notes.orEmpty()) "receiving, with their network" else "receiving") { it.lossReceiving }),
            shown?.let { p -> bothWays(p.lossSending, p.lossReceiving) { "${it.rounded()}%" } },
        )
        Graph("Bitrate", points, range.millis, scrub, onScrub, listOf(Series(LineBlue, "up, kbps") { it.kbpsUp }, Series(LineGreen, "down, kbps") { it.kbpsDown }),
            shown?.let { p -> bothWays(p.kbpsUp, p.kbpsDown) { it.rounded() } },
        )
        Strips(points, range.millis, scrub)
        Text("Press a graph to read a moment.", Modifier.padding(top = 10.dp), color = DemoColors.OnNavyMuted, fontSize = 12.sp)
        Details(provider, quality)
    }
}

/** Below the graphs: the call so far in rows, its log, the notes on its numbers and the provider's own numbers. */
@Composable
private fun Details(provider: String, quality: CallQuality?) {
    val log by LiveStats.log.collectAsState()
    val own by LokalCallingSdk.liveProviderStats.collectAsState()
    SectionTitle("This call so far")
    liveFacts(log, quality).forEach { fact -> FactRow(fact.label, fact.value, if (fact.bad) LineCoral else DemoColors.White) }
    quality?.notes.orEmpty().forEach { Text("· " + noteText(it), Modifier.padding(top = 4.dp), color = DemoColors.OnNavyMuted, fontSize = 11.sp, lineHeight = 14.sp) }
    SectionTitle("Call log")
    // The newest first, so it shows without scrolling.
    log.entries.asReversed().forEach { entry -> FactRow(millisText(entry.atMillis), entry.text, if (entry.bad) LineCoral else DemoColors.White, labelWidth = 76) }
    val numbers = liveProviderNumbers(own)
    SectionTitle("$provider's own numbers so far")
    if (numbers.isEmpty()) Text("None yet.", Modifier.padding(top = 4.dp), color = DemoColors.OnNavyMuted, fontSize = 12.sp)
    numbers.forEach { number ->
        FactRow(number.key, number.value, DemoColors.White, labelWidth = 170, mono = true)
        number.meaning?.let { Text(it, Modifier.padding(bottom = 2.dp), color = DemoColors.OnNavyMuted, fontSize = 10.sp, lineHeight = 13.sp) }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, Modifier.padding(top = 16.dp, bottom = 2.dp).semantics { heading() }, color = DemoColors.OnNavy, fontSize = 13.sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun FactRow(label: String, value: String, valueColor: Color, labelWidth: Int = 128, mono: Boolean = false) {
    Row(Modifier.padding(top = 4.dp).fillMaxWidth()) {
        Text(label, Modifier.width(labelWidth.dp), color = DemoColors.OnNavyMuted, fontSize = 12.sp, fontFamily = if (mono) FontFamily.Monospace else null)
        Text(value, Modifier.weight(1f), color = valueColor, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

/** Who is speaking at the shown moment, and each person's share of the talk so far. */
@Composable
private fun TalkShare(quality: CallQuality?, shown: LivePoint?) {
    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SpeakingChip("You", shown?.localSpeaking == true, LineBlue)
        if (shown?.noSoundArriving == true) Text("They · no sound arriving",
            Modifier.clip(RoundedCornerShape(8.dp)).background(PoorDot.copy(alpha = 0.25f)).padding(horizontal = 8.dp, vertical = 3.dp),
            color = DemoColors.White, fontSize = 12.sp)
        else SpeakingChip("They", shown?.remoteSpeaking == true, LineGreen)
    }
    val mine = quality?.localTalkMillis ?: 0
    val theirs = quality?.remoteTalkMillis ?: 0
    if (mine + theirs > 0) {
        Row(Modifier.padding(top = 8.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))) {
            if (mine > 0) Box(Modifier.weight(mine.toFloat()).fillMaxHeight().background(LineBlue))
            if (theirs > 0) Box(Modifier.weight(theirs.toFloat()).fillMaxHeight().background(LineGreen))
        }
    }
    Row(Modifier.padding(top = 4.dp).fillMaxWidth()) {
        Text("You ${millisText(mine)}", Modifier.weight(1f), color = DemoColors.OnNavyMuted, fontSize = 12.sp)
        // The notes say how far to trust it: a guess from volume, or the server's word.
        Text("They " + theirTalkText(theirs, quality?.notes.orEmpty()).replaceFirstChar { it.lowercase() }, color = DemoColors.OnNavyMuted, fontSize = 12.sp)
    }
}

@Composable
private fun SpeakingChip(who: String, speaking: Boolean, color: Color) {
    Text("$who · ${if (speaking) "speaking" else "quiet"}",
        Modifier.clip(RoundedCornerShape(8.dp)).background(if (speaking) color.copy(alpha = 0.25f) else DemoColors.Navy).padding(horizontal = 8.dp, vertical = 3.dp),
        color = if (speaking) DemoColors.White else DemoColors.OnNavyMuted, fontSize = 12.sp)
}

/** One line of a graph: its color, its name for the legend, and the number it draws of each point. */
private class Series(val color: Color, val label: String, val value: (LivePoint) -> Double?)

/** A dot of [color] and what that color stands for. */
@Composable
private fun LegendEntry(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(label, Modifier.padding(start = 4.dp), color = DemoColors.OnNavyMuted, fontSize = 10.sp, lineHeight = 12.sp, maxLines = 1)
    }
}

/** One number over the last [windowMillis]. [reading] is its value at the shown moment. */
@Composable
private fun Graph(name: String, points: List<LivePoint>, windowMillis: Long, scrub: Float?, onScrub: (Float?) -> Unit, series: List<Series>, reading: String?) {
    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(88.dp)) {
            Text(name, color = DemoColors.OnNavy, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            series.forEach { LegendEntry(it.color, it.label) }
        }
        Canvas(
            Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(6.dp)).background(DemoColors.Navy)
                .semantics { contentDescription = "$name graph" }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        onScrub((down.position.x / size.width).coerceIn(0f, 1f))
                        do {
                            val event = awaitPointerEvent()
                            event.changes.forEach { onScrub((it.position.x / size.width).coerceIn(0f, 1f)); it.consume() }
                        } while (event.changes.any { it.pressed })
                        onScrub(null)
                    }
                },
        ) {
            val end = points.lastOrNull()?.atMillis ?: return@Canvas
            val top = series.flatMap { s -> points.mapNotNull(s.value) }.maxOrNull()?.takeIf { it > 0 } ?: 1.0
            fun x(at: Long) = size.width * (1f - (end - at) / windowMillis.toFloat())
            fun y(value: Double) = size.height - 3f - (size.height - 6f) * (value / top).toFloat()
            series.forEach { s ->
                val path = Path()
                var drawing = false
                points.forEach { p ->
                    val v = s.value(p)
                    // A gap where nothing was measured, not a line to zero.
                    if (v == null) drawing = false
                    else { if (drawing) path.lineTo(x(p.atMillis), y(v)) else path.moveTo(x(p.atMillis), y(v)); drawing = true }
                }
                drawPath(path, s.color, style = Stroke(width = 2.dp.toPx()))
                points.lastOrNull()?.let { p -> s.value(p)?.let { drawCircle(s.color, 3.dp.toPx(), Offset(x(p.atMillis), y(it))) } }
            }
            scrub?.let { drawLine(Color.White.copy(alpha = 0.7f), Offset(size.width * it, 0f), Offset(size.width * it, size.height), 1.dp.toPx()) }
        }
        Text(reading ?: "–", Modifier.width(76.dp).padding(start = 8.dp), color = DemoColors.White, fontSize = 12.sp,
            fontWeight = FontWeight.Bold, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Along the same stretch: when each person spoke, and the events. Red: reconnecting, or no sound arriving from the
 * other person. Amber: muted or on hold.
 */
@Composable
private fun Strips(points: List<LivePoint>, windowMillis: Long, scrub: Float?) {
    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(88.dp)) {
            Text("Speaking", color = DemoColors.OnNavy, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            LegendEntry(LineBlue, "you"); LegendEntry(LineGreen, "they")
            LegendEntry(FairDot, "muted, held"); LegendEntry(PoorDot, "reconnecting, no sound")
        }
        Canvas(Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(6.dp)).background(DemoColors.Navy).semantics { contentDescription = "Speaking strips" }) {
            val end = points.lastOrNull()?.atMillis ?: return@Canvas
            fun x(at: Long) = size.width * (1f - (end - at) / windowMillis.toFloat())
            val band = size.height / 3
            // Each point covers the stretch since the one before it.
            points.zipWithNext().forEach { (before, p) ->
                val from = x(before.atMillis).coerceAtLeast(0f)
                val width = x(p.atMillis) - from
                fun fill(row: Int, color: Color) = drawRect(color, Offset(from, band * row + 1f), Size(width, band - 2f))
                if (p.localSpeaking) fill(0, LineBlue)
                if (p.remoteSpeaking) fill(1, LineGreen)
                if (p.reconnecting || p.noSoundArriving) fill(2, PoorDot) else if (p.muted || p.held) fill(2, FairDot)
            }
            scrub?.let { drawLine(Color.White.copy(alpha = 0.7f), Offset(size.width * it, 0f), Offset(size.width * it, size.height), 1.dp.toPx()) }
        }
        Spacer(Modifier.width(76.dp))
    }
}

/** Two readings as "sent / received". A dash keeps each on its own side when only one was measured. Null when neither was. */
private fun bothWays(first: Double?, second: Double?, text: (Double) -> String): String? =
    if (first == null && second == null) null else listOf(first, second).joinToString(" / ") { it?.let(text) ?: "–" }
