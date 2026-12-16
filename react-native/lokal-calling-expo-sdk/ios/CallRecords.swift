import ExpoModulesCore
import LokalReactNativeCore
import LokalSdkKmp

// A call as JS sees it. JS holds a handle's ID; the registry (`CallRegistry`) maps it back to the SDK's CallHandle.

struct CallRecord: Record {
  @Field var provider: String
  @Field var providerData: [String: Any]
}

struct CallContextRecord: Record {
  @Field var callId: String
  @Field var call: CallRecord
  @Field var direction: String
  @Field var metadata: [String: Any]?
  @Field var callType: String
}

struct CallStatusRecord: Record {
  @Field var type: String
  @Field var phase: String?
  @Field var reason: String?
  @Field var error: CallingErrorRecord?
}

struct AudioDeviceRecord: Record {
  @Field var route: String
  @Field var name: String?
}

struct CallStateRecord: Record {
  @Field var status: CallStatusRecord
  @Field var microphoneMuted: Bool
  @Field var audioRoute: String
  @Field var audioDevices: [AudioDeviceRecord]
  /// Epoch milliseconds, as a JS number.
  @Field var connectedAtMillis: Double?
  @Field var peer: String
  @Field var onHold: Bool
  @Field var systemIncomingCallVisible: Bool
}

struct CallerRecord: Record {
  @Field var name: String?
  @Field var imageUrl: String?
}

/// A handle as JS first gets it: its ID, what doesn't change, and its state and caller now.
struct CallHandleRecord: Record {
  @Field var id: String
  @Field var context: CallContextRecord
  @Field var state: CallStateRecord
  @Field var caller: CallerRecord
}

struct CallingEventRecord: Record {
  @Field var type: String
  @Field var handle: CallHandleRecord
  @Field var caller: CallerRecord?
  @Field var reason: String?
  @Field var error: CallingErrorRecord?
  @Field var durationSeconds: Int?
}

struct CallStateChangeRecord: Record {
  @Field var handle: String
  @Field var state: CallStateRecord
}

struct CallerChangeRecord: Record {
  @Field var handle: String
  @Field var caller: CallerRecord
}

struct CallReleasedRecord: Record {
  @Field var handle: String
}

struct CurrentCallChangeRecord: Record {
  @Field var call: CallHandleRecord?
}

extension CallContext {
  func toBridgeRecord() throws -> CallContextRecord {
    let call = CallRecord()
    call.provider = self.call.provider.code
    call.providerData = try BridgeJson.property("providerData", of: self.call) as? [String: Any] ?? [:]
    let record = CallContextRecord()
    record.callId = callId
    record.call = call
    record.direction = direction.name
    record.metadata = try BridgeJson.property("metadata", of: self) as? [String: Any]
    record.callType = callType.code
    return record
  }
}

extension CallStatus {
  func toBridgeRecord() -> CallStatusRecord {
    let record = CallStatusRecord()
    switch onEnum(of: self) {
    case .idle: record.type = "idle"
    case .ongoing(let ongoing):
      record.type = "ongoing"
      record.phase = ongoing.phase.name
    case .ended(let ended):
      record.type = "ended"
      record.reason = ended.reason.name
    case .failed(let failed):
      record.type = "failed"
      record.error = failed.error.toBridgeRecord()
    }
    return record
  }

  var isFinished: Bool {
    switch onEnum(of: self) {
    case .ended, .failed: return true
    case .idle, .ongoing: return false
    }
  }
}

extension AudioDevice {
  func toBridgeRecord() -> AudioDeviceRecord {
    let record = AudioDeviceRecord()
    record.route = route.name
    record.name = name
    return record
  }
}

extension CallState {
  func toBridgeRecord() -> CallStateRecord {
    let record = CallStateRecord()
    record.status = status.toBridgeRecord()
    record.microphoneMuted = microphoneMuted
    record.audioRoute = audioRoute.name
    record.audioDevices = audioDevices.map { $0.toBridgeRecord() }
    record.connectedAtMillis = connectedAtMillis.map { Double($0.int64Value) }
    record.peer = peer.name
    record.onHold = onHold
    record.systemIncomingCallVisible = systemIncomingCallVisible
    return record
  }
}

extension Caller {
  func toBridgeRecord() -> CallerRecord {
    let record = CallerRecord()
    record.name = name
    record.imageUrl = imageUrl
    return record
  }
}

extension CallingEvent {
  func toBridgeRecord(handle: CallHandleRecord) -> CallingEventRecord {
    let record = CallingEventRecord()
    record.handle = handle
    switch onEnum(of: self) {
    case .incomingCall(let incoming):
      record.type = "incoming_call"
      record.caller = incoming.caller.toBridgeRecord()
    case .outgoingCall:
      record.type = "outgoing_call"
    case .callConnected:
      record.type = "call_connected"
    case .callEnded(let ended):
      record.type = "call_ended"
      record.reason = ended.reason.name
      record.durationSeconds = Int(ended.durationSeconds)
    case .callFailed(let failed):
      record.type = "call_failed"
      record.error = failed.error.toBridgeRecord()
      record.durationSeconds = Int(failed.durationSeconds)
    }
    return record
  }
}
