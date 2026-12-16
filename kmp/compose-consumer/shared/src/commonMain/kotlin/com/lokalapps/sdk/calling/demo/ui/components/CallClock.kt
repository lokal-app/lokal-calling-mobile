package com.lokalapps.sdk.calling.demo.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.lokalapps.sdk.calling.CallState
import com.lokalapps.sdk.calling.CallStatus
import kotlinx.coroutines.delay
import kotlin.time.Clock

/** Whole seconds since the call connected, ticking each second while it goes on. The SDK's state doesn't tick. */
@Composable
internal fun rememberCallSeconds(state: CallState): Int {
    val connectedAt = state.connectedAtMillis
    val running = connectedAt != null && state.status is CallStatus.Ongoing
    var now by remember { mutableLongStateOf(nowMillis()) }
    LaunchedEffect(running, connectedAt) {
        while (running) { now = nowMillis(); delay(1_000) }
    }
    return if (connectedAt == null) 0 else ((now - connectedAt) / 1_000).coerceAtLeast(0).toInt()
}

private fun nowMillis(): Long = Clock.System.now().toEpochMilliseconds()
