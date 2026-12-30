package com.lokalapps.sdk.calling.internal.ringing

import com.lokalapps.sdk.calling.CallContext
import com.lokalapps.sdk.calling.Caller
import com.lokalapps.sdk.core.logging.Log
import com.lokalapps.sdk.calling.CallEndReason
import com.lokalapps.sdk.calling.CallHandle
import com.lokalapps.sdk.calling.CallingProvider
import com.lokalapps.sdk.calling.CallPhase
import com.lokalapps.sdk.calling.CallPush
import com.lokalapps.sdk.calling.CallState
import com.lokalapps.sdk.calling.CallStatus
import kotlin.concurrent.Volatile
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.JsonPrimitive

/**
 * Presents incoming calls using native ringing. Android posts a notification in the background;
 * iOS uses CallKit in the background and, when enabled, in the foreground.
 */
internal fun interface IncomingCallAlerts {
    /** [call] is ringing. The alert follows its state and goes away once it stops ringing. */
    fun ringing(call: CallHandle)

    /**
     * The user answered or declined [callId] while it rang: the ringtone stops now, not when the call leaves
     * INCOMING (answering can first ask for the microphone and fetch a token). Only Android uses it.
     */
    fun handled(callId: String) {}

    /**
     * A ring push arrived, before the SDK connects or the call rings. Called at once, inside `handlePush`:
     * iOS requires a VoIP push to show a call before the app's push callback returns. [expired] is true when
     * the call has already stopped ringing. Only iOS uses it.
     */
    fun ringPushed(push: CallPush, expired: Boolean) {}

    /**
     * A push with the SDK's key arrived but can't be read, inside `handlePush`. Only iOS uses it: it still has to
     * show a call for a VoIP push, or iOS ends the app and later stops delivering them.
     */
    fun unreadablePushed() {}

    /**
     * A cancel push arrived for [callId] over [provider], inside `handlePush`, ending it with [reason]. A call shown
     * for another provider's push is left alone. Only iOS uses it.
     */
    fun cancelPushed(callId: String, reason: CallEndReason, provider: CallingProvider) {}

    /**
     * The SDK dropped a ring push: its call ID is another provider's. The call shown for this push ends. One shown
     * for the owner's push, or for the owner's call, is left alone. Only iOS uses it.
     */
    fun pushNotOwned(push: CallPush) {}

    /** The SDK turned down [callId] without ringing it: busy, or a ring push whose call surely can't ring here. Only iOS uses it. */
    fun notRinging(callId: String) {}

    /**
     * The provider took the outgoing [call], which now rings the other phone. On iOS, CallKit shows the call as the
     * phone's own, with End, Mute and Hold. On Android, Telecom is told of it.
     */
    fun outgoing(call: CallHandle) {}
}

internal fun incomingCallRingingAllowed(inForeground: Boolean, foregroundRingingEnabled: Boolean): Boolean =
    !inForeground || foregroundRingingEnabled

/**
 * Whether the alert should show: while the call rings and the app isn't in front ([inFront]).
 * Emits false once the call stops ringing, then completes, so nothing stays subscribed to [inFront].
 */
internal fun ringAlert(state: Flow<CallState>, inFront: Flow<Boolean>): Flow<Boolean> =
    state.map { (it.status as? CallStatus.Ongoing)?.phase == CallPhase.INCOMING }
        .combine(inFront) { stillRinging, front -> stillRinging to (stillRinging && !front) }
        // After combine: stopping here cancels both inputs. Before it, combine would keep watching [inFront].
        .transformWhile { (stillRinging, show) -> emit(show); stillRinging }
        .distinctUntilChanged()

/**
 * Whether a call can ring while none of the app's screens is visible. Never asks. Android needs notifications
 * allowed for the app and the SDK's incoming-call channel left on. iOS rings through CallKit, which needs neither.
 */
internal expect fun platformCanRingInBackground(): Boolean

/** Set by the platform when the app starts; null where nothing is needed. */
internal object PlatformIncomingCallAlerts {
    @Volatile var current: IncomingCallAlerts? = null
}

/**
 * The caller of an incoming call. Name: the ring push's title, else the invitation's ([invited]), else
 * [CallerName]. A blank name is no name: Android's call notification can't be made with an empty one. Photo: the push's, else the invitation's. A photo must be https: the callee's phone fetches it.
 */
internal fun callerOf(context: CallContext, push: CallPush?, invited: Caller = Caller()): Caller {
    fun https(url: String?, from: String) = url?.takeIf { it.isNotBlank() }?.takeIf { it.startsWith("https://") }
        .also {
            if (it == null && !url.isNullOrBlank()) Log.unexpected("caller_image_not_https", mapOf("from" to from, "url" to url, "call_id" to context.callId)) {
                "Ignored the $from's image_url: it must be https, url=$url, callId=${context.callId}"
            }
        }
    return Caller(
        push?.title?.takeIf { it.isNotBlank() } ?: invited.name?.takeIf { it.isNotBlank() } ?: CallerName.of(context)?.takeIf { it.isNotBlank() },
        https(push?.imageUrl, "ring push") ?: https(invited.imageUrl, "invitation"),
    )
}

/**
 * How the alert names the caller when the ring push has no title. By default it reads `caller_name` from the
 * call's metadata. An app's own function replaces that entirely: its null means no name, never the metadata's.
 */
internal object CallerName {
    @Volatile var custom: ((CallContext) -> String?)? = null

    fun of(context: CallContext): String? = try {
        val custom = custom
        if (custom != null) custom(context)
        else (context.metadata?.get("caller_name") as? JsonPrimitive)?.takeIf { it.isString }?.content
    } catch (e: Exception) {
        Log.unexpected("caller_name_threw", mapOf("call_id" to context.callId), e) { "Caller name callback threw: callId=${context.callId}" }
        null
    }
}
