import ExpoModulesCore
import LokalReactNativeCore
import LokalSdkKmp

// The SDK's types as JS sees them: camelCase records, enums as their case names, and sealed types tagged by `type`.

struct ProviderMetadataRecord: Record {
  @Field var moduleVersion: String
  @Field var vendorSdkVersions: [String: String]
  @Field var extras: [String: String]
}

struct AvailableProviderRecord: Record {
  @Field var provider: String
  @Field var metadata: ProviderMetadataRecord
}

struct UnavailableProviderRecord: Record {
  @Field var provider: String
  @Field var reasonCode: String
  @Field var reasonMessage: String
  @Field var metadata: ProviderMetadataRecord
}

struct ProviderStatusReportRecord: Record {
  @Field var callingSdkVersion: String
  @Field var available: [AvailableProviderRecord]
  @Field var unavailable: [UnavailableProviderRecord]
}

struct ConfigurableProviderRecord: Record {
  @Field var provider: String
  @Field var metadata: ProviderMetadataRecord
}

struct ConfigurableProvidersRecord: Record {
  @Field var callingSdkVersion: String
  @Field var providers: [ConfigurableProviderRecord]
}

struct CallingErrorRecord: Record {
  @Field var code: String
  @Field var message: String
  @Field var providerCode: String?
}

struct ProviderOutcomeRecord: Record {
  @Field var type: String
  @Field var error: CallingErrorRecord?
}

struct ConnectResultRecord: Record {
  @Field var type: String
  @Field var error: CallingErrorRecord?
  @Field var providers: [String: ProviderOutcomeRecord]?
  @Field var unknownProviders: [String]?
}

struct CommandResultRecord: Record {
  @Field var type: String
  @Field var error: CallingErrorRecord?
}

struct ProviderConnectionRecord: Record {
  @Field var state: String
  @Field var error: CallingErrorRecord?
}

struct ConnectionsChangeRecord: Record {
  @Field var connections: [String: ProviderConnectionRecord]
}

extension ProviderMetadata {
  func toBridgeRecord() -> ProviderMetadataRecord {
    let record = ProviderMetadataRecord()
    record.moduleVersion = moduleVersion
    record.vendorSdkVersions = vendorSdkVersions
    record.extras = extras
    return record
  }
}

extension AvailableProvider {
  func toBridgeRecord() -> AvailableProviderRecord {
    let record = AvailableProviderRecord()
    record.provider = provider.code
    record.metadata = metadata.toBridgeRecord()
    return record
  }
}

extension UnavailableProvider {
  func toBridgeRecord() -> UnavailableProviderRecord {
    let record = UnavailableProviderRecord()
    record.provider = provider.code
    record.reasonCode = reasonCode
    record.reasonMessage = reasonMessage
    record.metadata = metadata.toBridgeRecord()
    return record
  }
}

extension ProviderStatusReport {
  func toBridgeRecord() -> ProviderStatusReportRecord {
    let record = ProviderStatusReportRecord()
    record.callingSdkVersion = callingSdkVersion
    record.available = available.map { $0.toBridgeRecord() }
    record.unavailable = unavailable.map { $0.toBridgeRecord() }
    return record
  }
}

extension ConfigurableProvider {
  func toBridgeRecord() -> ConfigurableProviderRecord {
    let record = ConfigurableProviderRecord()
    record.provider = provider.code
    record.metadata = metadata.toBridgeRecord()
    return record
  }
}

extension ConfigurableProviders {
  func toBridgeRecord() -> ConfigurableProvidersRecord {
    let record = ConfigurableProvidersRecord()
    record.callingSdkVersion = callingSdkVersion
    record.providers = providers.map { $0.toBridgeRecord() }
    return record
  }
}

/// One SDK value as the JSON text the SDK wrote. Nil when there is none, as with no call in progress.
struct JsonTextRecord: Record {
  @Field var json: String?
}

struct BackendMessageRecord: Record {
  @Field var provider: String
  @Field var body: [String: Any]
}

extension CallingError {
  func toBridgeRecord() -> CallingErrorRecord {
    let record = CallingErrorRecord()
    record.code = code.name
    record.message = message
    record.providerCode = providerCode
    return record
  }
}

extension ProviderOutcome {
  func toBridgeRecord() -> ProviderOutcomeRecord {
    let record = ProviderOutcomeRecord()
    switch onEnum(of: self) {
    case .online: record.type = "online"
    case .offline: record.type = "offline"
    case .afterCall: record.type = "after_call"
    case .failed(let failed):
      record.type = "failed"
      record.error = failed.error.toBridgeRecord()
    }
    return record
  }
}

extension ConnectResult {
  func toBridgeRecord() -> ConnectResultRecord {
    let record = ConnectResultRecord()
    switch onEnum(of: self) {
    case .noData(let noData):
      record.type = "no_data"
      record.error = noData.error.toBridgeRecord()
    case .applied(let applied):
      record.type = "applied"
      record.providers = Dictionary(uniqueKeysWithValues: applied.providers.map { ($0.key.code, $0.value.toBridgeRecord()) })
      record.unknownProviders = applied.unknownProviders
    }
    return record
  }
}

extension CommandResult {
  func toBridgeRecord() -> CommandResultRecord {
    let record = CommandResultRecord()
    switch onEnum(of: self) {
    case .accepted: record.type = "accepted"
    case .rejected(let rejected):
      record.type = "rejected"
      record.error = rejected.error.toBridgeRecord()
    }
    return record
  }
}

extension ProviderConnection {
  func toBridgeRecord() -> ProviderConnectionRecord {
    let record = ProviderConnectionRecord()
    record.state = state.name
    record.error = error?.toBridgeRecord()
    return record
  }
}

func connectionRecords(_ connections: [CallingProvider: ProviderConnection]) -> [String: ProviderConnectionRecord] {
  Dictionary(uniqueKeysWithValues: connections.map { ($0.key.code, $0.value.toBridgeRecord()) })
}

struct CallingOptionsRecord: Record {
  @Field var startOnSpeaker: Bool
  @Field var foregroundRingingEnabled: Bool
  @Field var ringtone: String?
  @Field var endCallWhenAppClosed: Bool
  @Field var showHangUpInNotification: Bool
  @Field var callKitIconName: String?
  @Field var showCallsInRecents: Bool
}

extension CallingOptions {
  func toBridgeRecord() -> CallingOptionsRecord {
    let record = CallingOptionsRecord()
    record.startOnSpeaker = startOnSpeaker
    record.foregroundRingingEnabled = foregroundRingingEnabled
    record.ringtone = ringtone
    record.endCallWhenAppClosed = endCallWhenAppClosed
    record.showHangUpInNotification = showHangUpInNotification
    record.callKitIconName = callKitIconName
    record.showCallsInRecents = showCallsInRecents
    return record
  }
}

/// JS's `configure`: only the keys JS sent are set; the SDK keeps the rest. `ringtone: null` is the phone's ringtone.
struct OptionsChangesRecord: Record {
  @Field var startOnSpeaker: ValueOrUndefined<Bool> = .undefined
  @Field var foregroundRingingEnabled: ValueOrUndefined<Bool> = .undefined
  @Field var ringtone: ValueOrUndefined<String?> = .undefined
  @Field var endCallWhenAppClosed: ValueOrUndefined<Bool> = .undefined
  @Field var showHangUpInNotification: ValueOrUndefined<Bool> = .undefined
  @Field var callKitIconName: ValueOrUndefined<String?> = .undefined
  @Field var showCallsInRecents: ValueOrUndefined<Bool> = .undefined

  func apply() {
    LokalCallingSdk.shared.configure { options in
      if case .value(let value) = startOnSpeaker { options.startOnSpeaker = value }
      if case .value(let value) = foregroundRingingEnabled { options.foregroundRingingEnabled = value }
      if case .value(let value) = ringtone { options.ringtone = value }
      if case .value(let value) = endCallWhenAppClosed { options.endCallWhenAppClosed = value }
      if case .value(let value) = showHangUpInNotification { options.showHangUpInNotification = value }
      if case .value(let value) = callKitIconName { options.callKitIconName = value }
      if case .value(let value) = showCallsInRecents { options.showCallsInRecents = value }
    }
  }
}
