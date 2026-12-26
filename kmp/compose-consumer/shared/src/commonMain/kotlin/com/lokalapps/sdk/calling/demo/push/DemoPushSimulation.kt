package com.lokalapps.sdk.calling.demo.push

import com.lokalapps.sdk.calling.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Stands in for the backend's call pushes. The ring push goes out once the call is really ringing, not when call() is
 * made: the microphone prompt may still be open then, or the call may fail. If the call then ends or fails before
 * it's answered, for any reason, a cancel push stops the other phone ringing. Main thread only.
 */
internal class DemoPushSimulation(
    /** How long a ring push rings, read when it goes out: the connected session's invitation timeout. */
    private val ringMillis: () -> Long,
    /** The ring push's `providerData` for a call's provider, its `provider_data` and its caller: the provider's own. */
    private val pushData: (provider: CallingProvider, providerData: JsonObject, callerId: String) -> JsonObject,
    private val send: (BackendPush) -> Unit,
    /** The cancel push's reason, read when it goes out: see [CancelReason]. */
    private val cancelReason: () -> String? = { null },
    /** The ring push's caller name and photo for a caller ID, read when the call is made: see [PushCaller]. */
    private val caller: (callerId: String) -> Pair<String?, String?> = { null to null },
    private val wallMillis: () -> Long = ::systemWallMillis,
) {
    /** Ring pushes for calls this phone started, waiting for the call to really start. */
    private val waitingRings = mutableMapOf<String, BackendPush>()

    /** Calls whose ring push went out and that haven't been answered yet. */
    private val pushedCalls = mutableSetOf<String>()

    /**
     * [callerId] is about to call with [callData], the backend's own call data. Its ring push, in the SDK's format,
     * waits for the call's OutgoingCall. Call data the SDK would refuse makes no push.
     */
    fun callMade(callData: JsonObject, callerId: String) {
        val callId = callData.text("call_id") ?: return
        val provider = callData.text("provider")?.let { CallingProvider.fromCode(it) } ?: return
        val providerData = callData["provider_data"] as? JsonObject ?: return
        waitingRings[callId] = BackendPush(
            CallPushAction.RING, callId, provider,
            providerData = pushData(provider, providerData, callerId),
            metadata = callData["metadata"] as? JsonObject,
            callType = callData.text("call_type")?.let { CallType.fromCode(it) } ?: CallType.AUDIO,
            title = caller(callerId).first,
            imageUrl = caller(callerId).second,
        )
    }

    /** The SDK refused the call data, so no call rings for it: its ring push is dropped. */
    fun callNotMade(callData: JsonObject) { callData.text("call_id")?.let { waitingRings.remove(it) } }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    fun onEvent(event: CallingEvent) {
        when (event) {
            is CallingEvent.OutgoingCall -> waitingRings.remove(event.callId)?.let {
                pushedCalls += event.callId
                send(it.copy(expiresAt = wallMillis() + ringMillis()))
            }
            is CallingEvent.CallConnected -> pushedCalls -= event.callId
            is CallingEvent.CallEnded, is CallingEvent.CallFailed -> {
                waitingRings -= event.callId
                if (pushedCalls.remove(event.callId)) send(BackendPush(CallPushAction.CANCEL, event.callId, event.call.provider, reason = cancelReason()))
            }
            else -> Unit
        }
    }
}

/**
 * What the demo's cancel push says, to test how the other phone's call ends. A real backend says
 * [ANSWERED_ELSEWHERE] when it rang several people for one call and another one answered.
 */
internal enum class CancelReason(val code: String?, val label: String) {
    CANCELLED(null, "Cancelled"),
    ANSWERED_ELSEWHERE("answered_elsewhere", "Someone else answered"),
    NO_ANSWER("no_answer", "No answer"),
}

/** Whether the demo's ring push names the caller and sends a photo, to test where the SDK's caller comes from. */
internal data class PushCaller(val name: Boolean = true, val photo: Boolean = true) {
    /** The push's title and image URL for a caller called [callerName]. Both say they came from the push. */
    fun forCaller(callerName: String): Pair<String?, String?> =
        (if (name) "$callerName · from the push" else null) to (if (photo) avatarUrl(callerName, PUSH_PHOTO) else null)
}

/** Photo colours, so the screen shows which source won: blue from the push, green from the call data. */
internal const val PUSH_PHOTO = "1E3A8A"
internal const val CALL_DATA_PHOTO = "166534"

/** A generated picture with the caller's initials on [background], standing in for a profile photo. */
internal fun avatarUrl(name: String, background: String) =
    "https://ui-avatars.com/api/?size=256&format=png&background=$background&color=FFFFFF&name=" + name.replace(" ", "+")

@OptIn(kotlin.time.ExperimentalTime::class)
private fun systemWallMillis(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()
