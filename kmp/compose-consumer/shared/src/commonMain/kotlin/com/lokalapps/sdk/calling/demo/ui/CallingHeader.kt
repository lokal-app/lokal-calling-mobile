package com.lokalapps.sdk.calling.demo.ui

import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.providers.DemoProviders
import com.lokalapps.sdk.calling.demo.navigation.*
import com.lokalapps.sdk.calling.demo.presentation.*
import com.lokalapps.sdk.calling.demo.sdk.*
import com.lokalapps.sdk.calling.demo.timeline.*
import com.lokalapps.sdk.calling.demo.ui.components.*

import androidx.compose.runtime.Composable
import com.lokalapps.sdk.calling.CallState
import com.lokalapps.sdk.calling.ProviderConnection

/**
 * The header for [route]: this device's user. The lobby adds the status chips under it. The call screen has none:
 * it draws its own.
 */
@Composable
internal fun CallingHeader(
    route: DemoRoute,
    userId: String,
    /** The setup's short description, such as Agora's channel. */
    setupSummary: String,
    connection: ProviderConnection,
    state: CallState,
    timeline: List<TimelineEntry>,
    startOnSpeaker: Boolean,
    onBack: (() -> Unit)?,
) {
    when (route) {
        DemoRoute.USERS -> DemoHeader("Two phones, one call", "Choose this device’s user.")
        DemoRoute.CREDENTIALS -> DemoHeader("${userName(userId)} · $userId", "Review or edit the credentials before connecting.", onBack)
        DemoRoute.CONNECTING -> DemoHeader("Connecting ${userName(userId)}", "Signing in to ${DemoProviders.picked.value.joinToString(" and ") { it.name }.ifEmpty { DemoProviders.selected.name }}…", onBack)
        DemoRoute.LOBBY -> DemoHeader("${userName(userId)} · $userId", setupSummary, onBack, backLabel = "Disconnect",
            metrics = listOf(
                HeaderMetric(if (connection.ready) "Online" else connection.state.name.lowercase(), "connection"),
                HeaderMetric(timeline.mapNotNull { it.callId.takeIf { _ -> it.kind == EntryKind.EVENT } }.distinct().size.toString(), "calls"),
                HeaderMetric(timeline.size.toString(), "entries"),
            ))
        DemoRoute.CALL -> Unit
    }
    if (route == DemoRoute.LOBBY) StatusChips(connection, state, startOnSpeaker)
}
