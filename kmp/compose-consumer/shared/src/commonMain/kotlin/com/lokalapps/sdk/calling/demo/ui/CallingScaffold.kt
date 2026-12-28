package com.lokalapps.sdk.calling.demo.ui

import com.lokalapps.sdk.calling.demo.navigation.*
import com.lokalapps.sdk.calling.demo.presentation.CallSummaryView
import com.lokalapps.sdk.calling.demo.presentation.DemoStatus
import com.lokalapps.sdk.calling.demo.presentation.SummaryOutcome
import com.lokalapps.sdk.calling.demo.presentation.StepKind
import com.lokalapps.sdk.calling.demo.presentation.SummaryRow
import com.lokalapps.sdk.calling.demo.presentation.TimelineStep
import com.lokalapps.sdk.calling.demo.presentation.SummarySection
import com.lokalapps.sdk.calling.demo.presentation.ValueTone
import com.lokalapps.sdk.calling.demo.presentation.openAtFirst
import com.lokalapps.sdk.calling.demo.presentation.summaryLines
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import com.lokalapps.sdk.calling.demo.presentation.Trust
import com.lokalapps.sdk.calling.demo.ui.components.CopyAction
import com.lokalapps.sdk.calling.demo.ui.theme.*

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.BottomSheetScaffoldState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The screen's frame: [header], the [pages], the last call's [summary] bar and the [status] line, with the Inspector
 * sheet over them.
 * A short landscape screen puts the header beside the pages. Without a header (the call screen), the pages fill it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CallingScaffold(
    sheet: BottomSheetScaffoldState,
    /** The system navigation bar's height, which the closed sheet peeks above. */
    navigationBar: Dp,
    inspector: @Composable () -> Unit,
    header: (@Composable () -> Unit)?,
    pages: @Composable (Modifier) -> Unit,
    status: DemoStatus,
    /** The last finished call, shown in a bar until the tester closes it. Null for no bar. */
    summary: CallSummaryView? = null,
    onDismissSummary: () -> Unit = {},
    /** The page shown. The error and summary pages close when it changes, so they never cover a call that just came in. */
    route: DemoRoute,
) {
    // The error being read in full. It keeps its text while open, though the line below may have moved on.
    var opened by remember(route) { mutableStateOf<String?>(null) }
    opened?.let { ErrorPage(it, onClose = { opened = null }) }
    // The summary being read in full. It keeps its call while open, though the bar may have moved on or closed.
    var summaryOpened by remember(route) { mutableStateOf<CallSummaryView?>(null) }
    summaryOpened?.let { SummaryPage(it, onClose = { summaryOpened = null }) }
    var lastBar by remember { mutableStateOf(summary) }
    // A standard (not modal) sheet: the screen above stays usable while the Inspector is open.
    BottomSheetScaffold(
        scaffoldState = sheet,
        sheetPeekHeight = 84.dp + navigationBar,
        sheetShape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
        sheetContainerColor = DemoColors.White,
        sheetShadowElevation = 8.dp,
        sheetDragHandle = {
            Box(Modifier.padding(top = 8.dp, bottom = 2.dp).size(width = 36.dp, height = 4.dp).background(DemoColors.Line, RoundedCornerShape(2.dp)))
        },
        sheetContent = { inspector() },
        containerColor = DemoColors.Paper,
    ) { sheetPadding ->
        val statusLine: @Composable () -> Unit = {
            // The bar keeps its call while it fades out, after the summary is gone.
            if (summary != null) lastBar = summary
            AnimatedVisibility(summary != null, enter = slideInVertically { it / 2 } + fadeIn(), exit = fadeOut()) {
                lastBar?.let { SummaryBar(it, onShow = { summaryOpened = it }, onDismiss = onDismissSummary) }
            }
            if (status.isError) ErrorLine(status.text, onOpen = { opened = status.text })
            else Text(status.text, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), color = DemoColors.Muted, fontSize = 13.sp)
        }
        // The keyboard's room is taken inside each layout, not here: taken here, an open keyboard made a small
        // phone held upright look like one in landscape, and the switch of layout cleared what was being typed.
        BoxWithConstraints(Modifier.fillMaxSize().padding(sheetPadding)) {
            // A phone in landscape is too short for the header above the page: the page got no height and
            // its buttons were out of reach. So the header and the page sit side by side, each scrolling.
            if (header == null) pages(Modifier.fillMaxSize().imePadding())
            else if (maxWidth > maxHeight && maxHeight < 480.dp) Row(Modifier.fillMaxSize().imePadding()) {
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start))) { header(); statusLine() }
                pages(Modifier.weight(1f).fillMaxHeight()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.End)))
            } else Column(Modifier.fillMaxSize().imePadding()) {
                header()
                pages(Modifier.weight(1f).fillMaxWidth())
                statusLine()
            }
        }
    }
}

/** An error on one red line. A provider's message can be long, so a tap opens the whole of it. */
@Composable
private fun ErrorLine(text: String, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).clip(RoundedCornerShape(10.dp)).background(DemoColors.RedSoft)
            .clickable(onClickLabel = "Show the whole error", onClick = onOpen).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text.lineSequence().first(), Modifier.weight(1f), color = DemoColors.Red, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("Details ›", Modifier.padding(start = 10.dp), color = DemoColors.Red, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

/** The whole of an error, on a page of its own: it scrolls, and its text can be selected or copied. */
@Composable
private fun ErrorPage(text: String, onClose: () -> Unit) {
    DetailPage("Error", DemoColors.Red, copy = { text }, onClose) {
        Text(text, Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = DemoColors.Ink, fontSize = 13.sp, lineHeight = 20.sp,
            fontFamily = FontFamily.Monospace)
    }
}

/** The colour that stands for how a call went: on the dark bar, and on the page. */
private fun SummaryOutcome.onDark(): Color = when (this) {
    SummaryOutcome.ENDED -> DemoColors.GreenSoft
    SummaryOutcome.NOT_CONNECTED -> DemoColors.AmberSoft
    SummaryOutcome.FAILED -> DemoColors.RedSoft
}

private fun SummaryOutcome.onLight(): Pair<Color, Color> = when (this) {
    SummaryOutcome.ENDED -> DemoColors.Green to DemoColors.GreenSoft
    SummaryOutcome.NOT_CONNECTED -> DemoColors.Amber to DemoColors.AmberSoft
    SummaryOutcome.FAILED -> DemoColors.Red to DemoColors.RedSoft
}

/**
 * The last finished call in a dark bar, like a snackbar: a dot in the outcome's colour, what happened, and the
 * provider, direction and reason under it. It stays until the tester closes it or the next call ends, since a tester
 * reads it at their own pace. A tap on it, or on "Details", opens the whole summary.
 */
@Composable
private fun SummaryBar(summary: CallSummaryView, onShow: () -> Unit, onDismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).clip(RoundedCornerShape(14.dp)).background(DemoColors.Navy)
            .clickable(onClickLabel = "Show the call summary", onClick = onShow).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).background(summary.outcome.onDark(), CircleShape))
        Column(Modifier.weight(1f).padding(start = 12.dp, top = 10.dp, bottom = 10.dp)) {
            Text(summary.title, color = DemoColors.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(summary.subtitle, color = DemoColors.OnNavyMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = onShow) { Text("Details", color = DemoColors.Code, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
        TextButton(onClick = onDismiss, modifier = Modifier.semantics { contentDescription = "Close the call summary" }) {
            Text("✕", color = DemoColors.OnNavyMuted, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * A finished call's summary on a page: how it went, its error if it failed, its values in groups, the timeline, and
 * then the SDK's own object, field by field. A tap on a value explains it. Copy takes the summary as JSON.
 */
@Composable
private fun SummaryPage(summary: CallSummaryView, onClose: () -> Unit) {
    val (strong, soft) = summary.outcome.onLight()
    var explained by remember { mutableStateOf<SummaryRow?>(null) }
    explained?.let { ExplainDialog(it, onClose = { explained = null }) }
    // Copy takes the JSON form, which the comparing script reads.
    DetailPage("Call summary", DemoColors.Ink, copy = { summary.json.ifEmpty { summary.raw } }, onClose) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(DemoColors.White).padding(18.dp)) {
                Text(summary.subtitle.substringAfterLast(" · "), Modifier.clip(RoundedCornerShape(50)).background(soft).padding(horizontal = 10.dp, vertical = 4.dp),
                    color = strong, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text(summary.title, Modifier.padding(top = 10.dp), color = DemoColors.Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(summary.subtitle.substringBeforeLast(" · "), Modifier.padding(top = 2.dp), color = DemoColors.Body, fontSize = 14.sp)
                Text(summary.callId, Modifier.padding(top = 8.dp), color = DemoColors.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            }
            summary.error?.let { error ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(DemoColors.RedSoft).padding(16.dp)) {
                    Text(error.code, color = DemoColors.Red, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(error.message, Modifier.padding(top = 4.dp), color = DemoColors.Ink, fontSize = 13.sp, lineHeight = 19.sp)
                    error.providerCode?.let { Text("Provider code: $it", Modifier.padding(top = 6.dp), color = DemoColors.Body, fontSize = 12.sp, fontFamily = FontFamily.Monospace) }
                }
            }
            summary.sections.forEach { section -> SummarySectionCard(section, onExplain = { explained = it }) }
            if (summary.timeline.isNotEmpty()) SummaryCard("Timeline") {
                summary.timeline.forEachIndexed { index, step -> TimelineRow(step, before = summary.timeline.getOrNull(index - 1), last = index == summary.timeline.lastIndex) }
                Text("Thick line: muted or on hold (amber), reconnecting (red). Thin strip: the packet loss sampled in that stretch. Green is under 3%, amber under 10%, red above.",
                    Modifier.padding(top = 8.dp), color = DemoColors.Muted, fontSize = 12.sp, lineHeight = 17.sp)
            }
            summary.providerStats?.let { stats ->
                var open by remember { mutableStateOf(false) }
                SummaryCard("The provider's own numbers", action = if (open) "Hide" else "Show", onAction = { open = !open }) {
                    if (open) {
                        Text(stats, Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(DemoColors.Paper).padding(12.dp),
                            color = DemoColors.Ink, fontSize = 12.sp, lineHeight = 18.sp, fontFamily = FontFamily.Monospace)
                        Text("What each key means", Modifier.padding(top = 12.dp), color = DemoColors.Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        summary.providerKeys.forEach { (key, meaning) ->
                            Text(key, Modifier.padding(top = 8.dp), color = DemoColors.Ink, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                            Text(meaning ?: "Not in the provider's guide.", color = if (meaning == null) DemoColors.Muted else DemoColors.Body, fontSize = 13.sp, lineHeight = 18.sp)
                        }
                    }
                    else Text("Numbers only this provider gives. The provider's guide lists them.", color = DemoColors.Muted, fontSize = 13.sp)
                }
            }
            summary.sdkJson?.let { SdkSummaryCard(it) }
        }
    }
}

/**
 * The summary as the SDK gave it, closed until asked for. Fields shows the Kotlin object: the main fields first, then
 * its groups, which open on a tap. JSON shows what `CallSummary.toJson()` writes, as an app would send it. Copy
 * gives the whole JSON whatever is open.
 */
@Composable
private fun SdkSummaryCard(json: JsonObject) {
    var shown by remember { mutableStateOf(false) }
    var fields by remember { mutableStateOf(true) }
    var open by remember { mutableStateOf(openAtFirst) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(DemoColors.White).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("From the SDK", color = DemoColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(if (fields) "CallSummary, as the app got it" else "CallSummary.toJson(), ready to send", color = DemoColors.Muted, fontSize = 12.sp)
            }
            CopyAction("Copy JSON") { prettySummaryJson.encodeToString(JsonElement.serializer(), json) }
            Text(if (shown) "Hide" else "Show", Modifier.clickable(role = Role.Button) { shown = !shown }.padding(4.dp), color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        if (!shown) return@Column
        Row(Modifier.padding(top = 10.dp, bottom = 6.dp).clip(RoundedCornerShape(8.dp)).background(DemoColors.Paper).selectableGroup()) {
            listOf("Fields" to true, "JSON" to false).forEach { (label, value) ->
                Text(label, Modifier.clip(RoundedCornerShape(8.dp)).background(if (fields == value) DemoColors.BlueSoft else Color.Transparent)
                    .selectable(selected = fields == value, role = Role.Tab) { fields = value }.padding(horizontal = 14.dp, vertical = 6.dp),
                    color = if (fields == value) DemoColors.Blue else DemoColors.Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
        summaryLines(json, fields, open).forEach { line ->
            val tap = if (line.group) Modifier.clickable(onClickLabel = if (line.open) "Close ${line.key}" else "Open ${line.key}") {
                open = if (line.open) open - line.path else open + line.path
            } else Modifier
            val valueColor = when { line.absent -> DemoColors.Muted; line.tone == ValueTone.PLAIN -> DemoColors.Ink; else -> line.tone.color() }
            Row(Modifier.fillMaxWidth().then(tap).padding(start = (line.depth * 14).dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                if (line.group) Text(if (line.open) "▾" else "▸", Modifier.width(16.dp), color = DemoColors.Blue, fontSize = 12.sp)
                val key = if (fields || line.plain) line.key else line.key + ":" + if (line.group && line.open) (if (line.array) " [" else " {") else ""
                Text(key, if (fields && !line.group) Modifier.weight(0.5f) else Modifier.padding(end = 6.dp),
                    color = if (line.group) DemoColors.Ink else DemoColors.Muted, fontSize = 12.sp, lineHeight = 17.sp, fontFamily = FontFamily.Monospace)
                line.value?.let {
                    Text(it, Modifier.weight(if (fields) 0.5f else 1f), color = if (line.group) DemoColors.Blue else valueColor, fontSize = 12.sp, lineHeight = 17.sp,
                        fontFamily = FontFamily.Monospace, fontWeight = if (line.absent) FontWeight.Normal else FontWeight.Bold)
                }
                if (line.group && line.value == null) Spacer(Modifier.weight(1f))
                line.hint?.takeIf { line.group && it.isNotEmpty() }?.let { hint ->
                    val warn = line.tone != ValueTone.PLAIN
                    Text(hint, Modifier.clip(RoundedCornerShape(50)).background(if (warn) DemoColors.AmberSoft else DemoColors.Paper).padding(horizontal = 8.dp, vertical = 2.dp),
                        color = if (warn) DemoColors.Amber else DemoColors.Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private val prettySummaryJson = Json { prettyPrint = true }

/** A white card with a [title], and an [action] on its right when given. */
@Composable
private fun SummaryCard(title: String, action: String? = null, onAction: () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(DemoColors.White).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), color = DemoColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            if (action != null) Text(action, Modifier.clickable(onClick = onAction).padding(4.dp), color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(4.dp))
        content()
    }
}

/** One group of the summary. A tap on a row explains it. A tag says when a value is a guess or wasn't measured. */
@Composable
private fun SummarySectionCard(section: SummarySection, onExplain: (SummaryRow) -> Unit) = SummaryCard(section.title) {
    section.rows.forEach { row ->
        Row(
            Modifier.fillMaxWidth().clickable(onClickLabel = "Explain ${row.label}") { onExplain(row) }.padding(vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(0.46f)) {
                Text(row.label, color = DemoColors.Body, fontSize = 14.sp)
                if (row.trust == Trust.ESTIMATE) Text(row.caution, Modifier.padding(top = 2.dp).clip(RoundedCornerShape(50)).background(DemoColors.AmberSoft).padding(horizontal = 7.dp, vertical = 1.dp),
                    color = DemoColors.Amber, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
            Text(row.value, Modifier.weight(0.54f), color = if (row.trust == Trust.NOT_MEASURED) DemoColors.Muted else row.tone.color(),
                fontSize = 14.sp, fontWeight = if (row.trust == Trust.NOT_MEASURED) FontWeight.Normal else FontWeight.Bold)
            Text("ⓘ", Modifier.padding(start = 6.dp), color = DemoColors.Muted, fontSize = 13.sp)
        }
    }
}

/**
 * One dot of the timeline, on a line that runs down the card. The line is thick and coloured through a mute, a hold
 * or a reconnect. A thin strip left of it grades the packet loss until the next dot.
 */
@Composable
private fun TimelineRow(step: TimelineStep, before: TimelineStep?, last: Boolean) = Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
    Text(step.at, Modifier.width(74.dp).padding(top = 4.dp, end = 8.dp), color = DemoColors.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace, textAlign = TextAlign.End)
    Box(Modifier.width(3.dp).fillMaxHeight().background(when (step.loss) {
        ValueTone.PLAIN -> Color.Transparent
        ValueTone.GOOD -> DemoColors.GreenSoft
        ValueTone.FAIR -> DemoColors.Amber
        ValueTone.BAD -> DemoColors.Red
    }))
    Column(Modifier.padding(start = 5.dp).width(14.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
        RailPiece(Modifier.height(8.dp), before?.stretch, hidden = before == null)
        Box(Modifier.size(12.dp).clip(CircleShape).background(step.kind.color(DemoColors.Muted)))
        RailPiece(Modifier.weight(1f), step.stretch, hidden = last)
    }
    Column(Modifier.weight(1f).padding(start = 10.dp, top = 4.dp, bottom = 14.dp)) {
        Text(step.title, color = step.kind.takeIf { it == StepKind.GOOD || it == StepKind.BAD }.color(DemoColors.Ink), fontSize = 14.sp, fontWeight = FontWeight.Bold)
        step.detail?.let { Text(it, color = DemoColors.Body, fontSize = 12.sp) }
    }
}

/** A piece of the timeline's line: thin and grey, or thick in a [stretch]'s colour. */
@Composable
private fun RailPiece(modifier: Modifier, stretch: StepKind?, hidden: Boolean) =
    Box(modifier.width(if (stretch == null) 2.dp else 6.dp).background(if (hidden) Color.Transparent else stretch.color(DemoColors.Line)))

private fun StepKind?.color(plain: Color): Color = when (this) {
    StepKind.GOOD -> DemoColors.Green
    StepKind.CARE -> DemoColors.Amber
    StepKind.BAD -> DemoColors.Red
    StepKind.PLAIN, null -> plain
}

private fun ValueTone.color(): Color = when (this) {
    ValueTone.PLAIN -> DemoColors.Ink
    ValueTone.GOOD -> DemoColors.Green
    ValueTone.FAIR -> DemoColors.Amber
    ValueTone.BAD -> DemoColors.Red
}

/** What one value of the summary is, how it was measured on this call, and how to read it. */
@Composable
private fun ExplainDialog(row: SummaryRow, onClose: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    confirmButton = { TextButton(onClick = onClose) { Text("Close", color = DemoColors.Blue, fontWeight = FontWeight.Bold) } },
    title = { Text(row.label, color = DemoColors.Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(row.value, color = if (row.trust == Trust.NOT_MEASURED) DemoColors.Muted else row.tone.color(), fontSize = 16.sp, fontWeight = FontWeight.Bold)
            ExplainPart("What it is", row.what)
            when (row.trust) {
                Trust.NOT_MEASURED -> ExplainPart("On this call", "The provider didn't measure it. That is not a zero. A very short call often has none.")
                else -> row.how?.let { ExplainPart(if (row.trust == Trust.ESTIMATE) "On this call · ${row.caution.lowercase()}" else "On this call", it) }
            }
            row.read?.let { ExplainPart("How to read it", "$it A rough guide of this demo, not the provider's.") }
            Text("In the SDK: ${row.field}", color = DemoColors.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        }
    },
)

@Composable
private fun ExplainPart(title: String, text: String) = Column {
    Text(title, color = DemoColors.Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    Text(text, Modifier.padding(top = 2.dp), color = DemoColors.Body, fontSize = 14.sp, lineHeight = 20.sp)
}

/** A page of its own over the screen, with a [title], Copy and Close. Its [content] scrolls and can be selected. */
@Composable
private fun DetailPage(title: String, titleColor: Color, copy: () -> String, onClose: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(DemoColors.Paper).windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), color = titleColor, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                CopyAction(value = copy)
                TextButton(onClick = onClose) { Text("Close", color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
            }
            SelectionContainer(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) { content() }
        }
    }
}

/** Asks before a back request that ends something: disconnecting, or ending or declining a call. */
@Composable
internal fun BackConfirmationDialog(request: BackRequest, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (request.action == BackAction.DISCONNECT) "Disconnect this device?" else if (request.incoming) "Decline this call?" else "End this call?") },
        text = { Text(if (request.action == BackAction.DISCONNECT) "You’ll return to the credential screen." else "You’ll return to the calling lobby.") },
        confirmButton = { TextButton(onClick = onConfirm) {
            Text(if (request.action == BackAction.DISCONNECT) "Disconnect" else if (request.incoming) "Decline" else "End call")
        } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Stay") } })
}
