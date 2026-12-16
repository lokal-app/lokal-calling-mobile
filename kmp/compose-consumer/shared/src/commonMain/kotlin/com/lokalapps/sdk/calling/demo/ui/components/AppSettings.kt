package com.lokalapps.sdk.calling.demo.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

/**
 * The microphone is off: a call failed for it, or only the settings page is left. Turning it on takes Core's next
 * step, the dialog or the settings page. The demo reads the permission again when the app comes back, and this closes
 * once it's on.
 */
@Composable
internal fun MicrophoneBlockedDialog(onOpenSettings: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("Turn on the microphone") },
        text = { Text("Calls need the microphone, and it's turned off for this app. Turn it on? If the system won't ask, this opens settings (on Android, under Permissions).") },
        confirmButton = { TextButton(onClick = onOpenSettings) { Text("Turn on") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } })
}
