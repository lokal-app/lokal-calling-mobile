package com.lokalapps.sdk.calling.demo.ui

import com.lokalapps.sdk.calling.demo.navigation.*
import com.lokalapps.sdk.calling.demo.ui.theme.*

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.BottomSheetScaffoldState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The screen's frame: [header], the [pages] and the [status] line, with the Inspector sheet over them.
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
    status: String,
) {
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
            Text(status, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), color = DemoColors.Muted, fontSize = 13.sp)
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
