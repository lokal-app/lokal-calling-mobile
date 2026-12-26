package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * The handler's live call objects, by call ID, and how session snapshots reach them. Each attempt is
 * finished and removed exactly once. Confined to the handler's dispatcher, like the handler itself.
 */
internal class AgoraCallStore(
    /** Creates the call object for an invitation the session admits. */
    private val newInvitation: (ProviderCallContext, ProviderCallState.Ongoing) -> AgoraProviderCall,
) {
    // Live call objects by callId; removed once finished.
    private val calls = mutableMapOf<String, AgoraProviderCall>()
    private val invitations = MutableSharedFlow<ProviderCall>(extraBufferCapacity = Channel.UNLIMITED)
    val incomingCalls: SharedFlow<ProviderCall> = invitations.asSharedFlow()

    fun register(attempt: AgoraProviderCall) { calls[attempt.context.callId] = attempt }

    /** Hang-up and cleanup drop the attempt at once, so its queued work can tell it's no longer wanted. */
    fun isWanted(attempt: AgoraProviderCall): Boolean = calls[attempt.context.callId] === attempt

    /**
     * Hands a session snapshot to its call object. Current snapshots may admit a new invitation;
     * buffered updates only deliver outcomes, because a buffered Ongoing snapshot may be stale.
     */
    fun route(snapshot: SessionCallState, current: Boolean = true) {
        val context = snapshot.context ?: return
        val next = snapshot.toCallState() ?: return
        val call = calls[context.callId]
        when {
            // The numbers first: core reads them as soon as it sees the call finished.
            next !is ProviderCallState.Ongoing -> call?.let { it.stats = snapshot.stats; finish(it, next) }
            !current -> Unit
            call != null -> call.publish(next)
            next.phase == CallPhase.INCOMING -> {
                val invitation = newInvitation(context, next)
                // Agora's session has this call already, so it's published from the start: a hang-up at once
                // goes to the session, and isn't taken for an outgoing call whose setup is still running.
                invitation.publish(next)
                calls[context.callId] = invitation
                invitations.tryEmit(invitation)
            }
        }
    }

    fun finish(call: AgoraProviderCall, outcome: ProviderCallState) {
        call.publish(outcome)
        if (calls[call.context.callId] === call) calls.remove(call.context.callId)
    }

    /** Ends attempts whose setup is still running, before cleanup stops that setup. */
    fun endPending(reason: CallEndReason) {
        calls.values.filter { !it.published }.forEach { finish(it, ProviderCallState.Ended(reason)) }
    }
}
