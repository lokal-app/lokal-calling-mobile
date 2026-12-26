package com.lokalapps.sdk.calling.demo.presentation

import com.lokalapps.sdk.calling.CallState
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.ProviderConnection

/**
 * The line above the Inspector. An error is drawn in red on one line, and a tap opens the whole of it: a provider's
 * message can run to many lines.
 */
internal data class DemoStatus(val text: String, val isError: Boolean = false)

/** The status line for the current call, or for the connection when there's no call. A failure of either is an error. */
internal fun CallState.displayStatus(connection: ProviderConnection): DemoStatus = DemoStatus(
    text = displayMessage(connection),
    isError = status is CallStatus.Failed || (status == CallStatus.Idle && connection.error != null),
)
