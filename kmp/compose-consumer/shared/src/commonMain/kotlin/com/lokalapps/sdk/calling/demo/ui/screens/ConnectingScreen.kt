package com.lokalapps.sdk.calling.demo.ui.screens

import com.lokalapps.sdk.calling.demo.providers.DemoProviders
import com.lokalapps.sdk.calling.demo.ui.components.*
import com.lokalapps.sdk.calling.demo.ui.theme.*

import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** While the provider signs this device in. */
@Composable
internal fun ConnectingPanel(onCancel: () -> Unit) {
    DemoCard {
        SectionHeading("Signing in", "${DemoProviders.selected.name} is connecting this device. It gives up after the connection timeout.",
            trailing = { CircularProgressIndicator(Modifier.size(22.dp), color = DemoColors.Blue, strokeWidth = 2.dp) })
        Spacer(Modifier.height(16.dp))
        DemoButton("Cancel", onCancel, ButtonStyle.SECONDARY)
    }
}
