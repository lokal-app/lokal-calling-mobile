package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.agora.media.CallStats
import kotlin.concurrent.Volatile
import kotlinx.coroutines.Job
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One Agora attempt. Commands go through the handler's session; state comes from session snapshots for this callId. */
internal class AgoraProviderCall(
    override val context: ProviderCallContext,
    initial: ProviderCallState.Ongoing,
    private val handler: AgoraCallingHandler,
) : ProviderCall {
    private val mutable = MutableStateFlow<ProviderCallState>(initial)
    override val state: StateFlow<ProviderCallState> = mutable.asStateFlow()
    val finished get() = mutable.value !is ProviderCallState.Ongoing
    /** False while outgoing setup runs; true once Agora's session publishes this attempt. An invitation is published from the start. */
    var published = false
        private set
    /** Outgoing setup task; null for invitations. */
    var setup: Job? = null
    /** The finished call's numbers. Set just before the call's last state. */
    @Volatile var stats: CallStats? = null
    override val quality: CallQuality? get() = stats?.quality
    override val providerStats: JsonObject? get() = stats?.providerStats
    override val liveQuality: StateFlow<CallQuality?> get() = handler.liveQuality
    override val liveProviderStats: StateFlow<JsonObject?> get() = handler.liveProviderStats

    /** Applies a session snapshot or a setup outcome. Ignored once the call has finished. */
    fun publish(next: ProviderCallState) {
        if (finished) return
        if (next is ProviderCallState.Ongoing) published = true
        mutable.value = next
    }

    override suspend fun accept() = command { handler.accept(context.callId) }
    override suspend fun reject(reason: RejectReason) = command { handler.rejectCall(context.callId, reason) }
    override suspend fun hangup() = command { handler.hangupCall(this) }
    override suspend fun end(reason: CallEndReason) = command { handler.endCall(this, ProviderCallState.Ended(reason)) }
    override suspend fun fail(error: CallingError) = command { handler.endCall(this, ProviderCallState.Failed(error)) }
    override suspend fun setMicrophoneMuted(muted: Boolean) = command { handler.setMicrophoneMuted(context.callId, muted) }
    override suspend fun selectAudioRoute(route: AudioRoute) = command { handler.selectAudioRoute(context.callId, route) }
    override fun ringing() { if (!finished) handler.ringing(context.callId) }
    override suspend fun setOnHold(onHold: Boolean) = command { handler.setOnHold(context.callId, onHold) }

    override fun toString() = "AgoraProviderCall(callId=${context.callId})"

    private inline fun command(action: () -> CommandResult): CommandResult =
        if (finished) CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "Agora call has ended."))
        else action()
}

internal fun SessionCallState.toCallState(): ProviderCallState? = when (this) {
    SessionCallState.Idle -> null
    is SessionCallState.Ongoing -> ProviderCallState.Ongoing(phase, microphoneMuted, connectedAtMillis, peer, onHold, audioRoute, audioDevices)
    is SessionCallState.Ended -> ProviderCallState.Ended(reason, durationSeconds)
    is SessionCallState.Failed -> ProviderCallState.Failed(error, durationSeconds)
}
