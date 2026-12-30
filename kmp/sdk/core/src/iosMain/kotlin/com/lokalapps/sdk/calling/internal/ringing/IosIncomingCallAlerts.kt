@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, ExperimentalStdlibApi::class)
package com.lokalapps.sdk.calling.internal.ringing

import com.lokalapps.sdk.calling.RING_CLOCK_ALLOWANCE_MILLIS
import com.lokalapps.sdk.calling.Call
import com.lokalapps.sdk.calling.CallContext
import com.lokalapps.sdk.calling.CallDirection
import com.lokalapps.sdk.calling.CallingProvider
import com.lokalapps.sdk.calling.CallEndReason
import com.lokalapps.sdk.calling.CallHandle
import com.lokalapps.sdk.calling.CallPhase
import com.lokalapps.sdk.calling.CallPush
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.CallingOptions
import com.lokalapps.sdk.calling.CommandResult
import com.lokalapps.sdk.calling.LokalCallingSdk
import com.lokalapps.sdk.calling.internal.runtime.RuntimeCall
import com.lokalapps.sdk.core.logging.Log
import kotlin.native.EagerInitialization
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import objcnames.classes.AVAudioSession
import platform.CallKit.*
import platform.Foundation.NSBundle
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSThread
import platform.Foundation.NSUUID
import platform.Foundation.timeIntervalSince1970
import platform.UIKit.UIApplication
import platform.UIKit.UIImage
import platform.UIKit.UIImagePNGRepresentation
import platform.UIKit.UIApplicationState
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_sync

/** Plugged in when the app loads, as Android's startup hook does. Creates nothing until a call rings. */
@Suppress("DEPRECATION", "unused")
@EagerInitialization
private val plugIn = run { PlatformIncomingCallAlerts.current = IosIncomingCallAlerts }

/**
 * Rings for an incoming call through CallKit, including in front when foreground ringing is enabled: iOS's own call screen, also over
 * the lock screen, with the caller's name, Answer and Decline. CallKit's Answer, Decline, End, Mute and Hold drive the
 * call; when the call ends any other way, CallKit is told. Answered in the app instead, CallKit lets it go. CallKit
 * rings with the app's ringtone ([CallingOptions.ringtone]), else the phone's.
 *
 * A ring push shows its call at once, even in front, as iOS requires for a VoIP push; the call joins it when it
 * rings. Answer or Decline tapped before then waits for the call. A cancel push, a busy rejection, or no call by
 * the push's `expiresAt` ends it.
 *
 * An outgoing call is started in CallKit too, once the provider has it: iOS then shows it as the phone's own call,
 * and CallKit's End, Mute and Hold drive it. CallKit keeps it until it ends. If CallKit refuses it, the call goes on
 * in the app only.
 *
 * For a call CallKit keeps, a mute made in the app is told to CallKit, so its Mute button agrees.
 *
 * Not on the simulator, which has no CallKit call screen. Main thread only, except the push calls.
 */
internal object IosIncomingCallAlerts : IncomingCallAlerts {
    private val alerts by lazy { IosCallAlerts() }
    override fun ringing(call: CallHandle) = alerts.ringing(call)
    override fun ringPushed(push: CallPush, expired: Boolean) = alerts.ringPushed(push, expired)
    override fun unreadablePushed() = alerts.unreadablePushed()
    override fun cancelPushed(callId: String, reason: CallEndReason, provider: CallingProvider) = alerts.cancelPushed(callId, reason, provider)
    override fun pushNotOwned(push: CallPush) = alerts.pushNotOwned(push)
    override fun notRinging(callId: String) = alerts.notRinging(callId)
    override fun outgoing(call: CallHandle) = alerts.outgoing(call)
    fun owns(uuid: NSUUID): Boolean = alerts.owns(uuid)
    fun shows(callId: String): Boolean = alerts.shows(callId)
}

internal class IosCallAlerts(
    private val scope: CoroutineScope = MainScope(),
    suppliedPresentation: CallKitPresentation? = null,
    private val onSimulator: Boolean = NSProcessInfo.processInfo.environment["SIMULATOR_UDID"] != null,
    private val inForeground: () -> Boolean = { UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive },
    private val options: () -> CallingOptions = { LokalCallingSdk.options },
    /** Holds or resumes a call. Null for a call that isn't the runtime's. Tests put their own in its place. */
    private val setOnHold: suspend (CallHandle, Boolean) -> CommandResult? = { call, onHold -> (call as? RuntimeCall)?.hold(onHold) },
    /** Whether the user is on an answered call outside the SDK, now and on each change. */
    private val otherCallAnswered: () -> Flow<Boolean> = { com.lokalapps.sdk.calling.internal.phonecalls.platformPhoneCalls.answered(MutableStateFlow(false)) },
) : IncomingCallAlerts {
    /** The calls CallKit shows now, by their CallKit ID. */
    private val shown = mutableMapOf<String, Shown>()
    private val ownership = CallKitOwnership()
    /** CallKit has given the app the audio session. It takes it away while it holds a call. */
    private val audioSessionActive = MutableStateFlow(false)
    /** Incoming calls ringing now, by call ID, so a ring push that comes after its call finds it. */
    private val ringingCalls = mutableMapOf<String, CallHandle>()
    private val ringingJobs = mutableMapOf<String, Job>()
    /**
     * Calls declined in CallKit, or dropped by a CallKit reset, before they rang, by call ID: each is rejected when it
     * rings. Each is kept for as long as its push could still ring.
     */
    private val declinedEarly = mutableMapOf<String, Job>()

    /** [provider] is the provider whose push showed the call, or null for a call that rang with no push. */
    private class Shown(val callId: String, val provider: CallingProvider? = null) {
        /** Null while a pushed call waits for its call to ring. */
        var call: CallHandle? = null
        /** CallKit's Answer took the call, so CallKit keeps it until it ends. */
        var answeredHere = false
        /** CallKit's Answer, tapped before the call rang. Fulfilled once the call is answered. */
        var earlyAnswer: CXAnswerCallAction? = null
        /** Ends a pushed call that never rings. */
        var deadline: Job? = null
        /** Follows the call for CallKit; stopped when CallKit resets. */
        var tracking: Job? = null
        /** An outgoing call, which CallKit keeps until it ends. */
        var outgoing = false
        /** CallKit performed the outgoing call's start, so it takes reports about the call. */
        var started = false
        var toldConnecting = false
        var toldConnected = false
        /** The mute CallKit last heard of, from its own action or from the app's. Its Mute button shows this. */
        var callKitMuted = false
        /** Waits for CallKit's mute actions to settle before one is acted on. */
        var muting: Job? = null
        /** The user is on an answered call outside the SDK. */
        var otherCallAnswered = false
        /** CallKit was asked to hold the call only so that it can resume it: see [handBack]. */
        var handingBack = false
        /** A mute from CallKit waits to settle. Until it has, the call's own mute isn't told to CallKit. */
        var mutePending = false
        /** A resume from CallKit that waits for the audio session. A newer hold stops it. */
        var resuming: Job? = null
        /** CallKit holds the call for another call, and gives it no sound until the hold ends. */
        var callKitHeld = false
        /** CallKit keeps the call, so it takes requests about it: an outgoing call it started, or one answered in CallKit. */
        val kept get() = if (outgoing) started else answeredHere
    }

    private val presentation by lazy { suppliedPresentation ?: NativeCallKitPresentation(CallKitDelegate(this)) }

    /** What CallKit shows now: as it starts, the phone's ringtone, no icon, and no Recents. */
    private var callKitLook = CallKitLook(ringtone = null, icon = null, inRecents = false)

    /**
     * Gives CallKit the app's choices ([CallingOptions.ringtone], [CallingOptions.callKitIconName] and
     * [CallingOptions.showCallsInRecents]) if they changed since the last call. A ringtone that isn't in the app's
     * bundle rings with the phone's, and an icon that isn't shows none. CallKit also plays its default for a file it
     * can't play, which can't be checked here.
     */
    private fun useLook(callId: String) {
        val chosen = options()
        val sound = chosen.ringtone?.takeIf { NSBundle.mainBundle.pathForResource(it, ofType = null) != null }
        if (chosen.ringtone != null && sound == null) {
            Log.unexpected("ringtone_failed", mapOf("call_id" to callId, "ringtone" to chosen.ringtone, "step" to "bundle")) {
                "The ringtone ${chosen.ringtone} isn't in the app's bundle: ringing with the phone's instead. callId=$callId"
            }
        }
        val icon = chosen.callKitIconName?.takeIf { UIImage.imageNamed(it) != null }
        if (chosen.callKitIconName != null && icon == null) {
            Log.unexpected("callkit_icon_failed", mapOf("call_id" to callId, "icon" to chosen.callKitIconName)) {
                "The CallKit icon ${chosen.callKitIconName} isn't in the app's bundle: CallKit shows none. callId=$callId"
            }
        }
        val look = CallKitLook(sound, icon, chosen.showCallsInRecents)
        if (look == callKitLook) return
        presentation.configure(look)
        callKitLook = look
        Log.i { "CallKit look: ringtone=${sound ?: "the phone's"}, icon=$icon, inRecents=${look.inRecents}" }
    }

    /** Calls shown and ended at once for unreadable pushes, by their CallKit ID, until CallKit has ended them. */
    private val placeholders = mutableSetOf<String>()

    /** Whether CallKit shows this call: the phone-call check skips the SDK's own calls. */
    fun owns(uuid: NSUUID): Boolean = ownership.owns(uuid.UUIDString)

    private fun shownFor(callId: String) = shown.entries.firstOrNull { it.value.callId == callId }

    /** Whether CallKit shows the call with this ID now. Other calls on the phone don't count. */
    fun shows(callId: String): Boolean = shownFor(callId) != null

    override fun ringing(call: CallHandle) {
        declinedEarly.remove(call.callId)?.let { forgetting ->
            forgetting.cancel()
            Log.i { "Declining the call declined in CallKit before it rang: callId=${call.callId}" }
            scope.launch {
                val result = call.reject()
                Log.d { "Early CallKit decline: callId=${call.callId}, result=$result" }
            }
            return
        }
        shownFor(call.callId)?.let { (uuid, entry) -> return attach(NSUUID(uuid), entry, call) }
        ringingCalls[call.callId] = call
        ringingJobs.remove(call.callId)?.cancel()
        ringingJobs[call.callId] = scope.launch {
            call.state.first { (it.status as? CallStatus.Ongoing)?.phase != CallPhase.INCOMING }
            if (ringingCalls[call.callId] === call) {
                ringingCalls.remove(call.callId)
                ringingJobs.remove(call.callId)
            }
        }
        val inForeground = inForeground()
        if (!incomingCallRingingAllowed(inForeground, LokalCallingSdk.options.foregroundRingingEnabled)) return
        if (onSimulator) return Log.i { "The simulator has no CallKit call screen; the call rings in the app only: callId=${call.callId}" }
        val uuid = NSUUID()
        val entry = Shown(call.callId).also { it.call = call }
        report(uuid, entry, call.caller.value.name)
        track(uuid, call)
    }

    override fun ringPushed(push: CallPush, expired: Boolean) = onMain { showPushed(push, expired) }

    private fun showPushed(push: CallPush, expired: Boolean) {
        if (onSimulator) return Log.i { "The simulator has no CallKit call screen; the push isn't shown: callId=${push.callId}" }
        // iOS still requires a call for the push: shown and ended at once, so the user can't answer it.
        if (push.callId in declinedEarly) return placeholder("a push for a call already declined or dropped, callId=${push.callId}")
        // iOS requires a call for every VoIP push, even a second one for a call CallKit already shows. Reporting
        // its ID again counts; CallKit refuses the duplicate, and the call it shows carries on.
        shownFor(push.callId)?.let { (uuid, _) ->
            return presentation.incoming(NSUUID(uuid), CXCallUpdate()) { error ->
                Log.i { "CallKit already shows the pushed call; reported it again: callId=${push.callId}, error=${error?.localizedDescription}" }
            }
        }
        // The call rings already, as another provider's: this push isn't its push, and must not join it.
        val ringing = ringingCalls[push.callId]
        if (ringing != null && ringing.context.call.provider != push.provider) return placeholder("a push for another provider's call, callId=${push.callId}")
        val uuid = NSUUID()
        val entry = Shown(push.callId, push.provider)
        report(uuid, entry, callerOf(CallContext(push.callId, Call(push.provider, push.providerData), CallDirection.INCOMING, push.metadata), push).name) {
            // iOS still requires the call to be shown; it goes again at once.
            if (expired) endPushed(uuid, CXCallEndedReasonUnanswered, "the call already stopped ringing")
        }
        if (expired) return
        if (ringing != null) return attach(uuid, entry, ringing)
        val left = (push.expiresAt ?: 0) - (NSDate().timeIntervalSince1970 * 1000).toLong()
        // By this phone's clock the ring is over, yet it was let through: the clock is fast. The allowance is the wait.
        val waitMillis = (if (left > 0) left else left + RING_CLOCK_ALLOWANCE_MILLIS).coerceIn(0, MAX_PUSH_WAIT_MILLIS)
        entry.deadline = scope.launch {
            delay(waitMillis)
            endPushed(uuid, CXCallEndedReasonUnanswered, "the call didn't ring before it expired")
        }
    }

    /** There's no call to ring, but iOS requires one for a VoIP push: show a plain call and end it at once. */
    override fun unreadablePushed() = onMain { placeholder("an unreadable push") }

    /** Shows a plain call and ends it at once, for a VoIP push that mustn't ring: iOS requires a call for each one. */
    private fun placeholder(why: String) {
        if (onSimulator) return
        val uuid = NSUUID()
        placeholders += uuid.UUIDString
        ownership.reported(uuid.UUIDString)
        val update = CXCallUpdate().apply { remoteHandle = CXHandle(type = CXHandleTypeGeneric, value = "unknown"); hasVideo = false }
        presentation.incoming(uuid, update) { error ->
            if (error == null) presentation.ended(uuid, CXCallEndedReasonFailed)
            if (error != null) ownership.ended(uuid.UUIDString)
            placeholders -= uuid.UUIDString
            Log.i { "Showed and ended a call for $why, as iOS requires: uuid=${uuid.UUIDString}, error=${error?.localizedDescription}" }
        }
    }

    override fun cancelPushed(callId: String, reason: CallEndReason, provider: CallingProvider) = onMain {
        shownFor(callId)?.let { (uuid, entry) ->
            // A call that rang is ended through its own state, which follow() reports. One shown for another
            // provider's push isn't this cancel's call.
            if (entry.call == null && entry.provider == provider) endPushed(NSUUID(uuid), endedReason(CallStatus.Ended(reason)), "a cancel push came, $reason")
        }
    }

    override fun pushNotOwned(push: CallPush) = onMain {
        shownFor(push.callId)?.let { (uuid, entry) ->
            if (entry.call == null && entry.provider == push.provider) endPushed(NSUUID(uuid), CXCallEndedReasonFailed, "its call ID is another provider's")
        }
    }

    override fun notRinging(callId: String) {
        shownFor(callId)?.let { (uuid, entry) ->
            if (entry.call == null) endPushed(NSUUID(uuid), CXCallEndedReasonFailed, "the SDK turned it down")
        }
    }

    override fun outgoing(call: CallHandle) {
        if (onSimulator) return Log.d { "The simulator has no CallKit call screen; the outgoing call shows in the app only: callId=${call.callId}" }
        if (call.state.value.status !is CallStatus.Ongoing) return
        val uuid = NSUUID()
        val entry = Shown(call.callId).also { it.call = call; it.outgoing = true }
        shown[uuid.UUIDString] = entry
        ownership.reported(uuid.UUIDString)
        useLook(call.callId)
        // Before CallKit replies: the call may end first, and CallKit must then be told.
        entry.tracking = scope.launch { followOutgoing(uuid, entry, call) }
        presentation.start(uuid, CXHandle(type = CXHandleTypeGeneric, value = call.callId)) { error ->
            if (error == null) return@start
            // CallKit has no such call, so there's none to skip in the phone-call check.
            ownership.ended(uuid.UUIDString)
            // A CallKit reset or the call's end may have dropped the call while CallKit took it.
            if (shown[uuid.UUIDString] !== entry) return@start
            // For example another call CallKit already shows: the call goes on in the app only.
            shown.remove(uuid.UUIDString)
            entry.tracking?.cancel()
            Log.unexpected("callkit_start_failed", mapOf("call_id" to call.callId, "error_domain" to error.domain.orEmpty(), "error_code" to error.code.toString())) {
                "CallKit didn't take the outgoing call: callId=${call.callId}, error=${error.localizedDescription}"
            }
        }
    }

    /** CallKit starts the outgoing call it was asked to: from now on it takes reports about the call. */
    fun started(action: CXStartCallAction) {
        val uuid = action.callUUID
        val entry = shown[uuid.UUIDString]?.takeIf { it.outgoing } ?: return action.fail()
        val call = entry.call ?: return action.fail()
        action.fulfill()
        entry.started = true
        // CallKit shows the handle, which is the call ID, unless it has a name. The call data names nobody, so the app's name shows.
        presentation.update(uuid, CXCallUpdate().apply {
            localizedCallerName = appName()
            hasVideo = false
            // So iOS offers "Hold & Accept" for a phone call, not "End & Accept".
            supportsHolding = true
            supportsGrouping = false
            supportsUngrouping = false
            supportsDTMF = false
        })
        Log.i { "Outgoing call started in CallKit: callId=${call.callId}, uuid=${uuid.UUIDString}" }
        progress(uuid, entry, (call.state.value.status as? CallStatus.Ongoing)?.phase)
        tellMute(uuid, entry, call)
    }

    /** Tells CallKit how far the outgoing call got, and when it ends without a CallKit action. */
    private suspend fun followOutgoing(uuid: NSUUID, entry: Shown, call: CallHandle) {
        val end = watchingOtherCalls(uuid, entry, call) {
            call.state.onEach {
                progress(uuid, entry, (it.status as? CallStatus.Ongoing)?.phase)
                tellMute(uuid, entry, call)
                tellResumed(uuid, entry, call)
            }.first { it.status !is CallStatus.Ongoing }.status
        }
        if (shown.remove(uuid.UUIDString) == null) return
        // CallKit knows the call only once it started it. Before that, [started] refuses the start, which ends it there.
        if (!entry.started) return
        presentation.ended(uuid, outgoingEndedReason(end))
        Log.i { "Told CallKit the outgoing call ended: callId=${call.callId}, status=$end" }
    }

    /** Tells CallKit, once each, that the other phone answered (connecting) and that the two are in the call (connected). */
    private fun progress(uuid: NSUUID, entry: Shown, phase: CallPhase?) {
        if (!entry.started) return
        val connected = phase == CallPhase.IN_CALL || phase == CallPhase.RECONNECTING
        if ((connected || phase == CallPhase.CONNECTING) && !entry.toldConnecting) {
            entry.toldConnecting = true
            presentation.connecting(uuid)
        }
        if (connected && !entry.toldConnected) {
            entry.toldConnected = true
            presentation.connected(uuid)
            Log.i { "Told CallKit the outgoing call connected: callId=${entry.callId}" }
        }
    }

    /** CallKit has no reason for a hang-up here, so every plain end of an outgoing call is "ended". */
    private fun outgoingEndedReason(status: CallStatus) = when ((status as? CallStatus.Ended)?.reason) {
        null -> CXCallEndedReasonFailed
        CallEndReason.NO_ANSWER -> CXCallEndedReasonUnanswered
        else -> CXCallEndedReasonRemoteEnded
    }

    private fun appName(): String? =
        (NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleDisplayName") ?: NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleName")) as? String

    /** Ends a pushed call that hasn't rung, and tells CallKit. */
    private fun endPushed(uuid: NSUUID, reason: CXCallEndedReason, why: String) {
        val entry = shown[uuid.UUIDString]?.takeIf { it.call == null } ?: return
        shown.remove(uuid.UUIDString)
        entry.deadline?.cancel()
        entry.earlyAnswer?.fail()
        presentation.ended(uuid, reason)
        Log.i { "Told CallKit the pushed call ended, $why: callId=${entry.callId}" }
    }

    /** The pushed call rang: CallKit's call now follows it, and an early Answer answers it. */
    private fun attach(uuid: NSUUID, entry: Shown, call: CallHandle) {
        entry.call = call
        (call as? RuntimeCall)?.setSystemIncomingCallVisible(true)
        entry.deadline?.cancel()
        Log.i { "The pushed call rang; CallKit shows it: callId=${call.callId}" }
        entry.earlyAnswer?.let { action ->
            entry.earlyAnswer = null
            accept(call, action)
        }
        track(uuid, call)
    }

    private fun report(uuid: NSUUID, entry: Shown, name: String?, then: () -> Unit = {}) {
        val update = CXCallUpdate().apply {
            remoteHandle = CXHandle(type = CXHandleTypeGeneric, value = name ?: entry.callId)
            localizedCallerName = name
            hasVideo = false
            // So iOS offers "Hold & Accept" for a phone call, not "End & Accept".
            supportsHolding = true
            supportsGrouping = false
            supportsUngrouping = false
            supportsDTMF = false
        }
        shown[uuid.UUIDString] = entry
        ownership.reported(uuid.UUIDString)
        (entry.call as? RuntimeCall)?.setSystemIncomingCallVisible(true)
        useLook(entry.callId)
        presentation.incoming(uuid, update) { error ->
            // A CallKit reset or an end may have dropped the call while CallKit took it.
            if (shown[uuid.UUIDString] !== entry) return@incoming
            if (error == null) {
                Log.i { "Ringing through CallKit: callId=${entry.callId}, uuid=${uuid.UUIDString}, ringtone=${callKitLook.ringtone ?: "the phone's"}, icon=${callKitLook.icon}" }
                then()
            } else {
                // For example Do Not Disturb, or a blocked caller: the call rings in the app only.
                ownership.ended(uuid.UUIDString)
                (entry.call as? RuntimeCall)?.setSystemIncomingCallVisible(false)
                shown.remove(uuid.UUIDString)?.deadline?.cancel()
                val message = "CallKit didn't take the call: callId=${entry.callId}, error=${error.localizedDescription}"
                // The user's own settings are expected; anything else shouldn't happen.
                if (error.code in USER_FILTERS) Log.w { message }
                else Log.unexpected("callkit_report_failed", mapOf("call_id" to entry.callId, "error_domain" to error.domain.orEmpty(),
                    "error_code" to error.code.toString())) { message }
            }
        }
    }

    /** Follows [call] in CallKit until it ends, and shows the caller's new name when a late ring push brings one. */
    private fun track(uuid: NSUUID, call: CallHandle) {
        val entry = shown[uuid.UUIDString] ?: return
        entry.tracking?.cancel()
        entry.tracking = scope.launch {
            val names = launch {
                call.caller.map { it.name }.distinctUntilChanged().drop(1).collect { name ->
                    if (uuid.UUIDString !in shown) return@collect
                    val update = CXCallUpdate().apply {
                        remoteHandle = CXHandle(type = CXHandleTypeGeneric, value = name ?: call.callId)
                        localizedCallerName = name
                    }
                    presentation.update(uuid, update)
                    Log.i { "Told CallKit the caller's new name: callId=${call.callId}, name=$name" }
                }
            }
            try { follow(uuid, call) } finally { names.cancel() }
        }
    }

    /** Tells CallKit when the call is answered in the app, or ends without a CallKit action. */
    private suspend fun follow(uuid: NSUUID, call: CallHandle) {
        val status = call.state.first { (it.status as? CallStatus.Ongoing)?.phase != CallPhase.INCOMING }.status
        val entry = shown[uuid.UUIDString] ?: return
        if (status is CallStatus.Ongoing && !entry.answeredHere) {
            shown.remove(uuid.UUIDString)
            presentation.ended(uuid, CXCallEndedReasonAnsweredElsewhere)
            return Log.i { "Answered in the app; CallKit lets the call go: callId=${call.callId}" }
        }
        val end = watchingOtherCalls(uuid, entry, call) {
            call.state.onEach { tellMute(uuid, entry, call); tellResumed(uuid, entry, call) }.first { it.status !is CallStatus.Ongoing }.status
        }
        if (shown.remove(uuid.UUIDString) == null) return
        presentation.ended(uuid, endedReason(end))
        Log.i { "Told CallKit the call ended: callId=${call.callId}, status=$end" }
    }

    private fun endedReason(status: CallStatus) = when ((status as? CallStatus.Ended)?.reason) {
        CallEndReason.REMOTE_HANGUP, CallEndReason.CANCELLED, CallEndReason.ENDED_BY_SERVER -> CXCallEndedReasonRemoteEnded
        CallEndReason.ANSWERED_ELSEWHERE -> CXCallEndedReasonAnsweredElsewhere
        CallEndReason.NO_ANSWER -> CXCallEndedReasonUnanswered
        CallEndReason.DECLINED, CallEndReason.LOCAL_HANGUP -> CXCallEndedReasonDeclinedElsewhere
        else -> CXCallEndedReasonFailed
    }

    /**
     * CallKit restarted and dropped every call it showed. As Apple asks, each of them ends: a call that rang is
     * declined or hung up, and one that hasn't rung yet is declined when it rings. Actions CallKit sent before are
     * void, so an early Answer is dropped. Calls already handed back to the app aren't in [shown] and carry on.
     */
    fun reset() {
        val dropped = shown.values.toList()
        val callIds = dropped.joinToString { it.callId }
        Log.unexpected("callkit_reset", mapOf("dropped_calls" to callIds)) { "CallKit reset: it dropped ${dropped.size} call(s): $callIds" }
        shown.clear()
        ownership.reset()
        placeholders.clear()
        dropped.forEach { entry ->
            entry.deadline?.cancel()
            entry.tracking?.cancel()
            entry.earlyAnswer = null
            val call = entry.call ?: return@forEach remember(entry.callId)
            ringingCalls.remove(call.callId)
            ringingJobs.remove(call.callId)?.cancel()
            (call as? RuntimeCall)?.setSystemIncomingCallVisible(false)
            scope.launch {
                // Hanging up a ringing call declines it. An Answer in progress can connect the call meanwhile; then
                // the call is hung up again.
                var result = call.hangup()
                if (result !is CommandResult.Accepted && call.state.value.status is CallStatus.Ongoing) result = call.hangup()
                Log.i { "Ended the call CallKit dropped: callId=${call.callId}, result=$result" }
            }
        }
    }

    fun answer(action: CXAnswerCallAction) {
        val entry = shown[action.callUUID.UUIDString] ?: return action.fail()
        entry.answeredHere = true
        val call = entry.call
        if (call == null) {
            entry.earlyAnswer = action
            return Log.i { "Answer from CallKit before the call rang; it's answered once it rings: callId=${entry.callId}" }
        }
        Log.i { "Answer from CallKit: callId=${call.callId}" }
        accept(call, action)
    }

    private fun accept(call: CallHandle, action: CXAnswerCallAction) = scope.launch {
        val result = call.accept()
        Log.d { "CallKit answer: callId=${call.callId}, result=$result" }
        if (result is CommandResult.Accepted) action.fulfill() else action.fail()
    }

    fun end(action: CXEndCallAction) {
        // Removed first, so following the call doesn't report this end back to CallKit.
        val entry = shown.remove(action.callUUID.UUIDString) ?: return action.fulfill()
        val call = entry.call
        if (call == null) {
            entry.deadline?.cancel()
            entry.earlyAnswer?.fail()
            remember(entry.callId)
            Log.i { "Decline from CallKit before the call rang; it's declined once it rings: callId=${entry.callId}" }
            return action.fulfill()
        }
        val ringing = (call.state.value.status as? CallStatus.Ongoing)?.phase == CallPhase.INCOMING
        Log.i { "${if (ringing) "Decline" else "End"} from CallKit: callId=${call.callId}" }
        scope.launch {
            val result = if (ringing) call.reject() else call.hangup()
            Log.d { "CallKit ${if (ringing) "decline" else "end"}: callId=${call.callId}, result=$result" }
        }
        action.fulfill()
    }

    /**
     * CallKit gave up waiting for [action] and shows it failed, for example an answer still waiting for its call to
     * ring. Each action is fulfilled or failed in time, so this shouldn't happen.
     */
    fun timedOut(action: CXAction) {
        val uuid = (action as? CXCallAction)?.callUUID?.UUIDString
        val callId = uuid?.let { shown[it]?.callId }
        val name = action::class.simpleName ?: "unknown"
        Log.unexpected("callkit_action_timed_out", mapOf("action" to name, "call_id" to callId.orEmpty(), "uuid" to uuid.orEmpty())) {
            "CallKit gave up waiting for an action: action=$name, actionId=${action.UUID.UUIDString}, callId=$callId, uuid=$uuid"
        }
    }

    /** Remembers a call declined or dropped before it rang, for as long as its push could still ring. */
    private fun remember(callId: String) {
        declinedEarly.remove(callId)?.cancel()
        declinedEarly[callId] = scope.launch {
            delay(MAX_PUSH_WAIT_MILLIS)
            declinedEarly.remove(callId)
        }
    }

    /** CallKit holds the call for another call, or resumes it: the same hold a phone call gives, so the other phone is told. */
    fun hold(action: CXSetHeldCallAction) {
        val uuid = action.callUUID
        val entry = shown[uuid.UUIDString] ?: return action.fail()
        val call = entry.call ?: return action.fail()
        val onHold = action.onHold
        Log.i { "${if (onHold) "Hold" else "Resume"} from CallKit: callId=${call.callId}" }
        // The newest action decides: a resume still waiting would undo a hold that came after it.
        entry.resuming?.cancel()
        if (!onHold) { entry.handingBack = false; return resume(action, entry, call) }
        scope.launch {
            val result = setOnHold(call, true)
            Log.d { "CallKit hold: callId=${call.callId}, onHold=true, result=$result" }
            // A hold that failed leaves no resume to ask for.
            if (result !is CommandResult.Accepted) { entry.handingBack = false; return@launch action.fail() }
            action.fulfill()
            // Only once the call is held: until then its state would read as a resume.
            if (shown[uuid.UUIDString] !== entry) return@launch
            entry.callKitHeld = true
            // The hold was asked for only to get this resume. With another call answered by now, CallKit's hold
            // is right, and the call is handed back when that call ends.
            if (entry.handingBack) {
                entry.handingBack = false
                if (!entry.otherCallAnswered) askResume(uuid, call)
            }
        }
    }

    /**
     * CallKit's resume. CallKit gives the audio session back only after the reply, and a provider that starts its
     * sound before that finds the microphone taken. So the reply comes first, and the call resumes once the session
     * is back, or after a short wait if CallKit never says so.
     */
    private fun resume(action: CXSetHeldCallAction, entry: Shown, call: CallHandle) {
        // A resume ends CallKit's hold whatever the call then does.
        entry.callKitHeld = false
        action.fulfill()
        entry.resuming = scope.launch {
            val active = withTimeoutOrNull(AUDIO_SESSION_WAIT_MILLIS) { audioSessionActive.first { it } } != null
            if (shown[action.callUUID.UUIDString] !== entry) return@launch
            if (!active) Log.w { "CallKit didn't give the audio session back; resuming the call anyway: callId=${call.callId}" }
            val result = setOnHold(call, false)
            Log.d { "CallKit hold: callId=${call.callId}, onHold=false, result=$result" }
            if (result is CommandResult.Accepted || call.state.value.status !is CallStatus.Ongoing) return@launch
            // The call is still held, and CallKit was already told it isn't. CallKit holds it again, so the two
            // agree and the user can resume once more.
            Log.w { "The call didn't resume; asking CallKit to hold it again: callId=${call.callId}" }
            presentation.hold(action.callUUID, onHold = true) { error ->
                Log.d { "Asked CallKit to hold the call again: callId=${call.callId}, error=${error?.localizedDescription}" }
            }
        }
    }

    /** Runs [block] while the call is followed, and watches for a call outside the SDK that ends and leaves this one held. */
    private suspend fun <T> watchingOtherCalls(uuid: NSUUID, entry: Shown, call: CallHandle, block: suspend () -> T): T = coroutineScope {
        val watch = launch {
            var answered = false
            otherCallAnswered().collectLatest { now ->
                val ended = answered && !now
                answered = now
                entry.otherCallAnswered = now
                if (!ended) return@collectLatest
                // Time for the call to resume by itself, as it does when CallKit held it.
                delay(HAND_BACK_CHECK_MILLIS)
                handBack(uuid, entry, call)
            }
        }
        try { block() } finally { watch.cancel() }
    }

    /**
     * The other call is over, and this one is still held though CallKit doesn't hold it. Seen with Agora after a swap
     * back from a mobile call that the other side then ended: iOS keeps the audio session, refuses it to the app, and
     * says nothing. CallKit gives the session back only as it resumes a call. So CallKit is asked to hold this call
     * and then to resume it.
     */
    private fun handBack(uuid: NSUUID, entry: Shown, call: CallHandle) {
        val state = call.state.value
        if (shown[uuid.UUIDString] !== entry || state.status !is CallStatus.Ongoing || !state.onHold) return
        // CallKit holds the call already, and nothing resumed it: only the resume is left to ask for.
        if (entry.callKitHeld) {
            Log.w { "The other call ended and CallKit still holds the call; asking CallKit to resume it: callId=${call.callId}" }
            return askResume(uuid, call)
        }
        // One hold is asked for at a time: its reply would otherwise undo a later one's.
        if (entry.handingBack) return
        Log.w { "The other call ended and the call is still held; asking CallKit to hold and resume it: callId=${call.callId}" }
        // The resume is asked for when CallKit's hold arrives, however late: see [hold].
        entry.handingBack = true
        presentation.hold(uuid, onHold = true) { error ->
            Log.d { "Asked CallKit to hold the call: callId=${call.callId}, error=${error?.localizedDescription}" }
            if (error != null && shown[uuid.UUIDString] === entry) entry.handingBack = false
        }
    }

    private fun askResume(uuid: NSUUID, call: CallHandle) = presentation.hold(uuid, onHold = false) { error ->
        Log.d { "Asked CallKit to resume the call: callId=${call.callId}, error=${error?.localizedDescription}" }
    }

    /** CallKit gave the audio session to the app, or took it away. */
    fun audioSession(active: Boolean) { audioSessionActive.value = active }

    /**
     * The call resumed while CallKit still holds it: the other call ended, and iOS doesn't end the hold by itself.
     * CallKit is asked to, since it gives the call its sound back only then. Its resume action follows.
     */
    private fun tellResumed(uuid: NSUUID, entry: Shown, call: CallHandle) {
        val state = call.state.value
        if (!entry.callKitHeld || state.status !is CallStatus.Ongoing || state.onHold) return
        entry.callKitHeld = false
        Log.i { "The call resumed; asking CallKit to end its hold: callId=${call.callId}" }
        presentation.hold(uuid, onHold = false) { error ->
            Log.d { "Asked CallKit to end the hold: callId=${call.callId}, error=${error?.localizedDescription}" }
            // CallKit still holds the call, so the next change of the call's state asks again.
            if (error != null && shown[uuid.UUIDString] === entry) entry.callKitHeld = true
        }
    }

    /**
     * CallKit's Mute, from the lock screen, the call pill or a headset. iOS also sends it by itself: in bursts while
     * a call joins, and again after a provider that mutes through the system's own mute, as Stream does. So it is
     * replied to at once, and acted on only once the burst settles and only if the call isn't already so. With the
     * app in front, its own button decides: CallKit is told the call's mute instead.
     */
    fun mute(action: CXSetMutedCallAction) {
        val uuid = action.callUUID
        val entry = shown[uuid.UUIDString] ?: return action.fail()
        val call = entry.call ?: return action.fail()
        val muted = action.muted
        // At once: CallKit gives up on an action that waits for the provider.
        action.fulfill()
        entry.callKitMuted = muted
        entry.mutePending = true
        val inFront = inForeground()
        entry.muting?.cancel()
        entry.muting = scope.launch {
            delay(MUTE_SETTLE_MILLIS)
            if (shown[uuid.UUIDString] !== entry) return@launch
            entry.mutePending = false
            if (call.state.value.microphoneMuted == muted) return@launch
            if (inFront) {
                Log.i { "Mute from CallKit left out, the app is in front: callId=${call.callId}, muted=$muted" }
                return@launch tellMute(uuid, entry, call)
            }
            Log.i { "Mute from CallKit: callId=${call.callId}, muted=$muted" }
            val result = call.microphone.setMuted(muted)
            Log.d { "CallKit mute: callId=${call.callId}, result=$result" }
            // A refused mute changes nothing in the call, so nothing else would correct CallKit's button.
            if (result !is CommandResult.Accepted) tellMute(uuid, entry, call)
        }
    }

    /**
     * Tells CallKit the call's mute when it isn't what CallKit last heard, so its Mute button shows the truth. Not
     * while a mute from CallKit waits to settle: the call isn't muted yet, and telling CallKit so would undo the mute.
     */
    private fun tellMute(uuid: NSUUID, entry: Shown, call: CallHandle) {
        val state = call.state.value
        if (entry.mutePending || !entry.kept || state.status !is CallStatus.Ongoing || state.microphoneMuted == entry.callKitMuted) return
        val muted = state.microphoneMuted
        entry.callKitMuted = muted
        presentation.mute(uuid, muted) { error ->
            Log.d { "Told CallKit the call's mute: callId=${call.callId}, muted=$muted, error=${error?.localizedDescription}" }
            // CallKit didn't take it, so the next change of the call's state tells it again.
            if (error != null && shown[uuid.UUIDString] === entry && !entry.mutePending && entry.callKitMuted == muted) entry.callKitMuted = !muted
        }
    }

    private companion object {
        /** The longest a pushed call waits for its call to ring: the SDK's longest invitation timeout. */
        const val MAX_PUSH_WAIT_MILLIS = 60_000L
        /** How long CallKit's mute actions get to settle. iOS sends them in bursts a few milliseconds apart. */
        const val MUTE_SETTLE_MILLIS = 500L
        /** How long a resume waits for CallKit to give the audio session back. It took about half a second on an iPhone. */
        const val AUDIO_SESSION_WAIT_MILLIS = 3_000L
        /** How long after a call outside the SDK ends before a call that is still held is handed back through CallKit. */
        const val HAND_BACK_CHECK_MILLIS = 1_500L

    }
}

/** Runs [block] on the main thread before returning: a push may come on any queue, and CallKit must hear of it at once. */
private inline fun onMain(crossinline block: () -> Unit) {
    if (NSThread.isMainThread) block() else dispatch_sync(dispatch_get_main_queue()) { block() }
}

/** CallKit's callbacks, on the main queue. Each hands over to [IosIncomingCallAlerts]. */
private class CallKitDelegate(private val alerts: IosCallAlerts) : NSObject(), CXProviderDelegateProtocol {
    override fun providerDidReset(provider: CXProvider) = alerts.reset()
    override fun provider(provider: CXProvider, performStartCallAction: CXStartCallAction) { arrived(performStartCallAction); alerts.started(performStartCallAction) }
    override fun provider(provider: CXProvider, performAnswerCallAction: CXAnswerCallAction) { arrived(performAnswerCallAction); alerts.answer(performAnswerCallAction) }
    override fun provider(provider: CXProvider, performEndCallAction: CXEndCallAction) { arrived(performEndCallAction); alerts.end(performEndCallAction) }
    override fun provider(provider: CXProvider, performSetMutedCallAction: CXSetMutedCallAction) { arrived(performSetMutedCallAction); alerts.mute(performSetMutedCallAction) }
    override fun provider(provider: CXProvider, performSetHeldCallAction: CXSetHeldCallAction) { arrived(performSetHeldCallAction); alerts.hold(performSetHeldCallAction) }

    /** Each action CallKit sends is logged as it arrives, by its own ID: one CallKit gives up on is then found here, or wasn't sent. */
    private fun arrived(action: CXCallAction) =
        Log.d { "CallKit action arrived: action=${action::class.simpleName}, actionId=${action.UUID.UUIDString}, uuid=${action.callUUID.UUIDString}" }
    override fun provider(provider: CXProvider, timedOutPerformingAction: CXAction) = alerts.timedOut(timedOutPerformingAction)

    // The SDK leaves the audio session to the provider. A resume waits for CallKit to hand it back.
    @ObjCSignatureOverride
    override fun provider(provider: CXProvider, didActivateAudioSession: AVAudioSession) {
        Log.i { "CallKit activated the audio session" }
        alerts.audioSession(active = true)
    }

    @ObjCSignatureOverride
    override fun provider(provider: CXProvider, didDeactivateAudioSession: AVAudioSession) {
        Log.i { "CallKit deactivated the audio session" }
        alerts.audioSession(active = false)
    }
}

/** CallKit rings with notifications off too, so iOS always can. */
internal actual fun platformCanRingInBackground(): Boolean = true

/** CallKit refusals caused by the user's own settings: Do Not Disturb, or a blocked caller. Expected, so not reported. */
private val USER_FILTERS = setOf(CXErrorCodeIncomingCallErrorFilteredByDoNotDisturb, CXErrorCodeIncomingCallErrorFilteredByBlockList)

/** What CallKit shows of the app: its ringtone (a file in the bundle; null, the phone's), its icon (an image's name), and Recents. */
internal data class CallKitLook(val ringtone: String?, val icon: String?, val inRecents: Boolean)

/** What [IosCallAlerts] tells CallKit. Tests put a fake in its place, since the simulator has no CallKit call screen. */
internal interface CallKitPresentation {
    fun configure(look: CallKitLook)
    fun incoming(uuid: NSUUID, update: CXCallUpdate, completion: (NSError?) -> Unit)
    fun ended(uuid: NSUUID, reason: CXCallEndedReason)
    fun update(uuid: NSUUID, update: CXCallUpdate)
    /** Asks CallKit to start an outgoing call. Its delegate then gets the start action. */
    fun start(uuid: NSUUID, handle: CXHandle, completion: (NSError?) -> Unit)
    /** The other phone answered the outgoing call. */
    fun connecting(uuid: NSUUID)
    /** The two phones are in the outgoing call. */
    fun connected(uuid: NSUUID)
    /** Asks CallKit to show the call as muted or not. Its delegate then gets the mute action. */
    fun mute(uuid: NSUUID, muted: Boolean, completion: (NSError?) -> Unit)
    /** Asks CallKit to hold the call or end its hold. Its delegate then gets the hold action. */
    fun hold(uuid: NSUUID, onHold: Boolean, completion: (NSError?) -> Unit)
}

private class NativeCallKitPresentation(private val delegate: CXProviderDelegateProtocol) : CallKitPresentation {
    private val provider = CXProvider(configuration(CallKitLook(ringtone = null, icon = null, inRecents = false)))
        .also { it.setDelegate(delegate, queue = dispatch_get_main_queue()) }
    override fun configure(look: CallKitLook) { provider.configuration = configuration(look) }
    // Apple doesn't say which queue the reply comes on, and it changes what the main thread uses: run it there.
    override fun incoming(uuid: NSUUID, update: CXCallUpdate, completion: (NSError?) -> Unit) =
        provider.reportNewIncomingCallWithUUID(uuid, update) { error ->
            if (NSThread.isMainThread) completion(error) else dispatch_async(dispatch_get_main_queue()) { completion(error) }
        }
    override fun ended(uuid: NSUUID, reason: CXCallEndedReason) = provider.reportCallWithUUID(uuid, endedAtDate = null, reason = reason)
    override fun update(uuid: NSUUID, update: CXCallUpdate) = provider.reportCallWithUUID(uuid, updated = update)
    private val controller by lazy { CXCallController() }
    override fun start(uuid: NSUUID, handle: CXHandle, completion: (NSError?) -> Unit) =
        request(CXStartCallAction(callUUID = uuid, handle = handle), completion)
    override fun mute(uuid: NSUUID, muted: Boolean, completion: (NSError?) -> Unit) =
        request(CXSetMutedCallAction(callUUID = uuid, muted = muted), completion)
    override fun hold(uuid: NSUUID, onHold: Boolean, completion: (NSError?) -> Unit) =
        request(CXSetHeldCallAction(callUUID = uuid, onHold = onHold), completion)
    private fun request(action: CXAction, completion: (NSError?) -> Unit) =
        controller.requestTransaction(CXTransaction(action = action)) { error ->
            if (NSThread.isMainThread) completion(error) else dispatch_async(dispatch_get_main_queue()) { completion(error) }
        }
    override fun connecting(uuid: NSUUID) = provider.reportOutgoingCallWithUUID(uuid, startedConnectingAtDate = null)
    override fun connected(uuid: NSUUID) = provider.reportOutgoingCallWithUUID(uuid, connectedAtDate = null)
    private fun configuration(look: CallKitLook) = CXProviderConfiguration().apply {
        maximumCallGroups = 1u
        maximumCallsPerCallGroup = 1u
        supportsVideo = false
        supportedHandleTypes = setOf(CXHandleTypeGeneric)
        includesCallsInRecents = look.inRecents
        ringtoneSound = look.ringtone
        iconTemplateImageData = look.icon?.let(UIImage::imageNamed)?.let(::UIImagePNGRepresentation)
    }
}
