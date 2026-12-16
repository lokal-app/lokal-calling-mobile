package com.lokalapps.sdk.calling.internal.ringing

import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Visibility and dismissal must not wait for obsolete image work to finish cancelling. */
internal suspend fun <T> ringingNotification(
    visible: Flow<Boolean>,
    updates: Flow<T>,
    show: (T) -> Unit,
    hide: () -> Unit,
): Unit = coroutineScope {
    var updating: Job? = null
    var generation = 0L
    try {
        visible.collect { visibleNow ->
            val current = ++generation
            if (!visibleNow) hide()
            updating?.cancel()
            updating = if (visibleNow) launch {
                updates.collect { if (generation == current) show(it) }
            } else null
        }
    } finally {
        ++generation
        hide()
        updating?.cancel()
    }
}
