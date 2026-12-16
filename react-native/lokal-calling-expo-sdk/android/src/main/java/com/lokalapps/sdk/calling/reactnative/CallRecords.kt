package com.lokalapps.sdk.calling.reactnative

import com.lokalapps.sdk.calling.AudioDevice
import com.lokalapps.sdk.calling.CallContext
import com.lokalapps.sdk.calling.CallState
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.Caller
import com.lokalapps.sdk.calling.CallingEvent
import com.lokalapps.sdk.core.reactnative.json.toBridgeMap
import expo.modules.kotlin.records.Field
import expo.modules.kotlin.records.Record

// A call as JS sees it. JS holds a handle's ID; the registry ([CallRegistry]) maps it back to the SDK's CallHandle.

internal class CallRecord : Record {
    @Field var provider: String = ""
    @Field var providerData: Map<String, Any?> = emptyMap()
}

internal class CallContextRecord : Record {
    @Field var callId: String = ""
    @Field var call: CallRecord = CallRecord()
    @Field var direction: String = ""
    @Field var metadata: Map<String, Any?>? = null
    @Field var callType: String = ""
}

internal class CallStatusRecord : Record {
    @Field var type: String = ""
    @Field var phase: String? = null
    @Field var reason: String? = null
    @Field var error: CallingErrorRecord? = null
}

internal class AudioDeviceRecord : Record {
    @Field var route: String = ""
    @Field var name: String? = null
}

internal class CallStateRecord : Record {
    @Field var status: CallStatusRecord = CallStatusRecord()
    @Field var microphoneMuted: Boolean = false
    @Field var audioRoute: String = ""
    @Field var audioDevices: List<AudioDeviceRecord> = emptyList()
    /** Epoch milliseconds, as a JS number. */
    @Field var connectedAtMillis: Double? = null
    @Field var peer: String = ""
    @Field var onHold: Boolean = false
    @Field var systemIncomingCallVisible: Boolean = false
}

internal class CallerRecord : Record {
    @Field var name: String? = null
    @Field var imageUrl: String? = null
}

/** A handle as JS first gets it: its ID, what doesn't change, and its state and caller now. */
internal class CallHandleRecord : Record {
    @Field var id: String = ""
    @Field var context: CallContextRecord = CallContextRecord()
    @Field var state: CallStateRecord = CallStateRecord()
    @Field var caller: CallerRecord = CallerRecord()
}

internal class CallingEventRecord : Record {
    @Field var type: String = ""
    @Field var handle: CallHandleRecord = CallHandleRecord()
    @Field var caller: CallerRecord? = null
    @Field var reason: String? = null
    @Field var error: CallingErrorRecord? = null
    @Field var durationSeconds: Int? = null
}

internal class CallStateChangeRecord : Record {
    @Field var handle: String = ""
    @Field var state: CallStateRecord = CallStateRecord()
}

internal class CallerChangeRecord : Record {
    @Field var handle: String = ""
    @Field var caller: CallerRecord = CallerRecord()
}

internal class CallReleasedRecord : Record {
    @Field var handle: String = ""
}

internal class CurrentCallChangeRecord : Record {
    @Field var call: CallHandleRecord? = null
}

/** The call the call deep link opened the app for. */
internal class OpenedForCallRecord : Record {
    @Field var call: CallHandleRecord? = null
}

internal fun CallContext.toBridgeRecord() = CallContextRecord().also { record ->
    record.callId = callId
    record.call = CallRecord().also {
        it.provider = call.provider.code
        it.providerData = call.providerData.toBridgeMap()
    }
    record.direction = direction.name
    record.metadata = metadata?.toBridgeMap()
    record.callType = callType.code
}

internal fun CallStatus.toBridgeRecord() = CallStatusRecord().also { record ->
    when (this) {
        CallStatus.Idle -> record.type = "idle"
        is CallStatus.Ongoing -> {
            record.type = "ongoing"
            record.phase = phase.name
        }
        is CallStatus.Ended -> {
            record.type = "ended"
            record.reason = reason.name
        }
        is CallStatus.Failed -> {
            record.type = "failed"
            record.error = error.toBridgeRecord()
        }
    }
}

internal fun AudioDevice.toBridgeRecord() = AudioDeviceRecord().also { record ->
    record.route = route.name
    record.name = name
}

internal fun CallState.toBridgeRecord() = CallStateRecord().also { record ->
    record.status = status.toBridgeRecord()
    record.microphoneMuted = microphoneMuted
    record.audioRoute = audioRoute.name
    record.audioDevices = audioDevices.map(AudioDevice::toBridgeRecord)
    record.connectedAtMillis = connectedAtMillis?.toDouble()
    record.peer = peer.name
    record.onHold = onHold
    record.systemIncomingCallVisible = systemIncomingCallVisible
}

internal fun Caller.toBridgeRecord() = CallerRecord().also { record ->
    record.name = name
    record.imageUrl = imageUrl
}

internal fun CallingEvent.toBridgeRecord(handle: CallHandleRecord) = CallingEventRecord().also { record ->
    record.handle = handle
    when (this) {
        is CallingEvent.IncomingCall -> {
            record.type = "incoming_call"
            record.caller = caller.toBridgeRecord()
        }
        is CallingEvent.OutgoingCall -> record.type = "outgoing_call"
        is CallingEvent.CallConnected -> record.type = "call_connected"
        is CallingEvent.CallEnded -> {
            record.type = "call_ended"
            record.reason = reason.name
            record.durationSeconds = durationSeconds
        }
        is CallingEvent.CallFailed -> {
            record.type = "call_failed"
            record.error = error.toBridgeRecord()
            record.durationSeconds = durationSeconds
        }
    }
}

internal val CallStatus.isFinished: Boolean get() = this is CallStatus.Ended || this is CallStatus.Failed
