package com.lokalapps.sdk.calling.demo.ui.inspector

import com.lokalapps.sdk.calling.demo.controller.CallController
import com.lokalapps.sdk.calling.demo.data.DemoSetup
import com.lokalapps.sdk.calling.demo.sdk.TestDocument
import com.lokalapps.sdk.calling.demo.sdk.pretty
import com.lokalapps.sdk.calling.demo.ui.components.*
import com.lokalapps.sdk.calling.demo.presentation.Tone
import com.lokalapps.sdk.calling.demo.ui.theme.*

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The Test data tab, collected from [controller]. */
@Composable
internal fun TestDataPanel(controller: CallController, bottomInset: Dp, modifier: Modifier = Modifier) {
    val setup by controller.setup.input.collectAsState()
    val edits by controller.inspector.testDataEdits.collectAsState()
    // Defaults follow the form, so they're rebuilt whenever it changes.
    val config = remember(setup) { controller.inspector.testDataConfig() }
    // The connect document's default carries the Accept check's step mode, so it's read again when that changes.
    val stepMode = controller.acceptCheck.choice.collectAsState().value.mode
    val defaultFor = remember(stepMode) { { document: TestDocument, setup: DemoSetup -> controller.inspector.testDataDefault(document, setup) } }
    TestDataContent(config, defaultFor, edits, controller.inspector::saveTestData, controller.inspector::resetTestData, controller.inspector::resetAllTestData, bottomInset, modifier)
}

/**
 * The exact JSON the demo sends, editable. Edits apply to the next connect, call or token request,
 * so a bad token answer, say, can be tried in the middle of a call. Defaults come from [config].
 */
@Composable
private fun TestDataContent(
    config: DemoSetup?,
    defaultFor: (TestDocument, DemoSetup) -> String,
    edits: Map<TestDocument, String>,
    onSave: (TestDocument, String) -> Unit,
    onReset: (TestDocument) -> Unit,
    onResetAll: () -> Unit,
    bottomInset: Dp,
    modifier: Modifier,
) {
    Column(modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
        .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp + bottomInset),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val resetAll: (@Composable () -> Unit)? = if (edits.isEmpty()) null else {
            {
                TextButton(onClick = onResetAll) {
                    Text("Reset all", color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        SectionHeading("Test data", "The exact JSON the demo sends. Edits apply to the next connect, call or token request.", trailing = resetAll)
        if (config == null) Text("Choose a user first: the defaults come from their config.", color = DemoColors.Muted, fontSize = 13.sp)
        else TestDocument.entries.forEach { document ->
            DocumentCard(document, defaultFor(document, config), edits[document],
                onSave = { onSave(document, it) }, onReset = { onReset(document) })
        }
    }
}

/** One document: its default or edited JSON, and an editor that only saves valid JSON. */
@Composable
private fun DocumentCard(document: TestDocument, default: String, edited: String?, onSave: (String) -> Unit, onReset: () -> Unit) {
    val current = edited ?: default
    var editing by remember(document) { mutableStateOf(false) }
    var draft by remember(document) { mutableStateOf(current) }
    var problem by remember(document) { mutableStateOf<String?>(null) }
    DemoCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(document.title, Modifier.weight(1f), color = DemoColors.Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            if (edited != null) StatusChip("Modified", Tone.INFO) else StatusChip("Default", Tone.NEUTRAL)
        }
        Text(document.about, Modifier.padding(top = 4.dp), color = DemoColors.Muted, fontSize = 12.sp, lineHeight = 17.sp)
        if (editing) {
            OutlinedTextField(draft, { draft = it; problem = null }, Modifier.fillMaxWidth().padding(top = 12.dp),
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp, color = DemoColors.Ink),
                minLines = 6, shape = RoundedCornerShape(12.dp), isError = problem != null)
            problem?.let {
                Text("Not saved: $it", Modifier.padding(top = 6.dp), color = DemoColors.Red, fontSize = 12.sp, lineHeight = 17.sp)
            }
            TextButton(onClick = {
                // Indents the draft, or says why it can't be read.
                try { draft = document.read(draft).pretty() } catch (e: IllegalArgumentException) { problem = e.message }
            }, contentPadding = PaddingValues(end = 12.dp)) {
                Text("Format", color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DemoButton("Save", {
                    val why = document.problem(draft)
                    when {
                        why != null -> problem = why
                        // Saving the default text is the same as resetting.
                        draft.trim() == default.trim() -> { onReset(); editing = false }
                        else -> { onSave(draft); editing = false }
                    }
                }, modifier = Modifier.weight(1f))
                DemoButton("Cancel", { editing = false; problem = null }, ButtonStyle.SECONDARY, modifier = Modifier.weight(1f))
            }
        } else {
            CodeBlock(current)
            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DemoButton("Edit", { draft = current; problem = null; editing = true }, ButtonStyle.SECONDARY, modifier = Modifier.weight(1f))
                if (edited != null) DemoButton("Reset", onReset, ButtonStyle.SECONDARY, modifier = Modifier.weight(1f))
            }
        }
    }
}
