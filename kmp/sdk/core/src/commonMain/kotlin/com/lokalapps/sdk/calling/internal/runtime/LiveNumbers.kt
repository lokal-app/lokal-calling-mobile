package com.lokalapps.sdk.calling.internal.runtime

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** The call in progress's numbers so far, as its provider reports them. All null with no call. */
internal class LiveNumbers {
    private val qualityMutable = MutableStateFlow<CallQuality?>(null)
    val quality: StateFlow<CallQuality?> = qualityMutable.asStateFlow()
    private val providerStatsMutable = MutableStateFlow<JsonObject?>(null)
    val providerStats: StateFlow<JsonObject?> = providerStatsMutable.asStateFlow()
    private val providerStatsJsonMutable = MutableStateFlow<String?>(null)
    /** [providerStats] as JSON text, set with it. */
    val providerStatsJson: StateFlow<String?> = providerStatsJsonMutable.asStateFlow()

    /**
     * Shows the provider's numbers for [call] until the call ends. [isActive] says whether [call] is the active
     * call: only then are its numbers shown. [mayClear] says, once it has ended, whether the numbers are still
     * this call's to clear: not when another call took over meanwhile.
     */
    suspend fun follow(call: RuntimeCall, providerCall: ProviderCall, isActive: () -> Boolean, mayClear: () -> Boolean) = coroutineScope {
        clear()
        // A provider's numbers never stop a call: a fault in them ends only its watcher.
        val following = launch {
            try {
                providerCall.liveQuality.collect { if (isActive()) qualityMutable.value = it; if (it != null) call.sample(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.unexpected("live_quality_failed", mapOf("call_id" to call.callId), e) { "The provider's live quality stopped: callId=${call.callId}, problem=$e" }
            }
        }
        val followingStats = launch {
            try {
                providerCall.liveProviderStats.collect { if (isActive()) setProviderStats(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.unexpected("live_stats_failed", mapOf("call_id" to call.callId), e) { "The provider's live numbers stopped: callId=${call.callId}, problem=$e" }
            }
        }
        call.state.first { it.status !is CallStatus.Ongoing }
        following.cancel(); followingStats.cancel()
        if (mayClear()) clear()
    }

    private fun clear() { qualityMutable.value = null; setProviderStats(null) }

    private fun setProviderStats(stats: JsonObject?) { providerStatsMutable.value = stats; providerStatsJsonMutable.value = stats?.toString() }
}
