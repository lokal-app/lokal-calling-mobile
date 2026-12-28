package com.lokalapps.sdk.calling.demo.ui.components

import com.lokalapps.sdk.calling.demo.presentation.Tone
import com.lokalapps.sdk.calling.demo.ui.theme.*

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Building blocks shared by every demo screen, in the Payment demo's style.

/**
 * A row that is one switch for a screen reader: its label, its state and its tap. The row's own `Switch` takes a
 * null `onCheckedChange`, so the row is 48 dp high at least, as the switch alone was.
 */
internal fun Modifier.switchRow(on: Boolean, onChange: (Boolean) -> Unit): Modifier =
    heightIn(min = 48.dp).toggleable(value = on, role = Role.Switch, onValueChange = onChange)

/** A white card with a thin border on the paper background. */
@Composable
internal fun DemoCard(
    modifier: Modifier = Modifier,
    border: Color = DemoColors.Line,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = DemoColors.White,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, border),
    ) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

/** A card's title and one line of explanation, with an optional action on the right. */
@Composable
internal fun SectionHeading(title: String, copy: String, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, color = DemoColors.Ink, fontSize = 18.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold)
            Text(copy, Modifier.padding(top = 4.dp), color = DemoColors.Muted, fontSize = 13.sp, lineHeight = 19.sp)
        }
        trailing?.invoke()
    }
}

/** A small rounded label, such as "connected" or "muted". The word carries the meaning; the colour repeats it. */
@Composable
internal fun StatusChip(label: String, tone: Tone) {
    Surface(color = tone.background, shape = RoundedCornerShape(99.dp)) {
        Text(label, Modifier.padding(horizontal = 9.dp, vertical = 5.dp), color = tone.foreground,
            fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

internal enum class ButtonStyle { PRIMARY, SECONDARY, DANGER }

/** A full-width button, 48dp tall. */
@Composable
internal fun DemoButton(label: String, onClick: () -> Unit, style: ButtonStyle = ButtonStyle.PRIMARY, enabled: Boolean = true,
    modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(12.dp)
    val size = modifier.fillMaxWidth().heightIn(min = 48.dp)
    val disabledBackground = Color(0xFFEEF1F5)
    val disabledText = Color(0xFF98A2B3)
    when (style) {
        ButtonStyle.SECONDARY -> OutlinedButton(onClick, size, enabled, shape,
            colors = ButtonDefaults.outlinedButtonColors(containerColor = DemoColors.BlueSoft, contentColor = Color(0xFF274786),
                disabledContainerColor = disabledBackground, disabledContentColor = disabledText),
            border = BorderStroke(1.dp, if (enabled) DemoColors.BlueBorder else DemoColors.Line),
        ) { Text(label, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
        else -> Button(onClick, size, enabled, shape,
            colors = ButtonDefaults.buttonColors(
                containerColor = if (style == ButtonStyle.DANGER) DemoColors.Red else DemoColors.Blue, contentColor = DemoColors.White,
                disabledContainerColor = disabledBackground, disabledContentColor = disabledText),
        ) { Text(label, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
    }
}

/** Copies [value] to the clipboard and says "Copied" for a moment. [value] runs only when tapped. */
@Suppress("DEPRECATION")
@Composable
internal fun CopyAction(label: String = "Copy", value: () -> String) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    TextButton(onClick = {
        clipboard.setText(AnnotatedString(value()))
        copied = true
        scope.launch { delay(1_400); copied = false }
    }) {
        Text(if (copied) "Copied" else label, color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

/** Raw text on navy, in monospace. Selectable, so any part can be copied. */
@Composable
internal fun CodeBlock(text: String) {
    SelectionContainer {
        Text(text, Modifier.fillMaxWidth().padding(top = 6.dp).background(DemoColors.Navy, RoundedCornerShape(9.dp)).padding(12.dp),
            color = DemoColors.Code, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 17.sp)
    }
}

/**
 * One SDK call or value, shown exactly: what went in and what came out.
 * [method] names it, for example `LokalCallingSdk.connect()`. [input] and [output] are shown as given.
 * [demoError] is a mistake in the demo's own data, so the SDK was never called.
 */
@Composable
internal fun RawPanel(
    method: String,
    emptyMessage: String,
    input: String? = null,
    output: String? = null,
    demoError: String? = null,
    loading: Boolean = false,
    defaultExpanded: Boolean = false,
) {
    var expanded by remember { mutableStateOf(defaultExpanded) }
    val shown = demoError ?: output
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(method, color = DemoColors.Ink, fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text(
                    when {
                        loading -> "Requesting…"
                        demoError != null -> "Not sent: the demo's data is invalid"
                        output != null -> "Exact SDK response"
                        else -> "No response yet"
                    },
                    Modifier.padding(top = 3.dp), color = if (demoError != null) DemoColors.Red else DemoColors.Muted, fontSize = 11.sp,
                )
            }
            if (shown != null) CopyAction { shown }
            TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "Hide raw" else "Show raw", color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (expanded) {
            input?.let { RawLabel("Submitted input"); CodeBlock(it) }
            if (shown != null) {
                if (input != null) RawLabel(if (demoError != null) "Problem" else "Output")
                CodeBlock(shown)
            } else Text(emptyMessage, Modifier.padding(top = 8.dp), color = DemoColors.Muted, fontSize = 13.sp, lineHeight = 19.sp)
        }
    }
}

@Composable
private fun RawLabel(text: String) {
    Text(text, Modifier.padding(top = 12.dp), color = DemoColors.Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
}

/** One screen's scrolling page, centred and at most 560 dp wide. */
@Composable
internal fun DemoPage(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(DemoColors.Paper).verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(16.dp), content = content)
    }
}
