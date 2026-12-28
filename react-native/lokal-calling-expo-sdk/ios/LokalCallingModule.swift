import ExpoModulesCore
import Foundation
import LokalReactNativeCore
import LokalSdkKmp

private let connectionsChangeEvent = "onConnectionsChange"
private let callingEvent = "onCallingEvent"
private let currentCallChangeEvent = "onCurrentCallChange"
// Android only: the call deep link opened the app. On iOS, CallKit shows the call, so it never fires.
private let openedForCallEvent = "onOpenedForCall"
private let backendMessageEvent = "onBackendMessage"
private let callSummaryEvent = "onCallSummary"
private let liveCallQualityChangeEvent = "onLiveCallQualityChange"
private let liveProviderStatsChangeEvent = "onLiveProviderStatsChange"

// How long a summary waits for its call's last event to go to JS, and how often it looks. The SDK sends the two
// together, so this is ample.
private let lastEventWaitMillis: UInt64 = 2_000
private let lastEventPollMillis: UInt64 = 10

/// The calls whose last event went to JS. A summary waits for its call here, so JS gets the two in the SDK's order.
private final class EndedCalls: @unchecked Sendable {
  private let lock = NSLock()
  private var callIds: [String] = []

  func add(_ callId: String) {
    lock.withLock { () -> Void in
      callIds.append(callId)
      // A call with no summary stays here, so the list is bounded.
      if callIds.count > 32 { callIds.removeFirst() }
    }
  }

  /// Whether the call's last event went to JS. The call is then forgotten: it has one summary.
  func take(_ callId: String) -> Bool {
    lock.withLock { () -> Bool in
      guard let index = callIds.firstIndex(of: callId) else { return false }
      callIds.remove(at: index)
      return true
    }
  }
}

final class UnknownCallingProviderException: GenericException<String> {
  override var code: String { "ERR_UNKNOWN_CALLING_PROVIDER" }

  override var reason: String {
    "No Calling provider '\(param)'. Known: \(CallingProvider.allCases.map(\.code).joined(separator: ", "))."
  }
}

final class UnknownAudioRouteException: GenericException<String> {
  override var code: String { "ERR_UNKNOWN_AUDIO_ROUTE" }

  override var reason: String {
    "No audio route '\(param)'. Known: \(AudioRoute.allCases.map(\.name).joined(separator: ", "))."
  }
}

final class InvalidCallDataException: GenericException<String> {
  override var code: String { "ERR_INVALID_CALL_DATA" }

  override var reason: String {
    "The call data can't be read: \(param)"
  }
}

/// Calling's API for JS.
public final class LokalCallingModule: Module {
  private var connectionsTask: Task<Void, Never>?
  private var eventsTask: Task<Void, Never>?
  private var currentCallTask: Task<Void, Never>?
  private var backendMessagesTask: Task<Void, Never>?
  private var summariesTask: Task<Void, Never>?
  private var liveQualityTask: Task<Void, Never>?
  private var liveStatsTask: Task<Void, Never>?
  // Made with the module, not lazily: a Swift `lazy var` isn't thread-safe, and the event tasks and JS's calls reach it
  // from different threads. Two registries would hand JS IDs the other one doesn't know.
  private let calls = CallRegistry()
  private let endedCalls = EndedCalls()
  // The live numbers go to JS from two threads: the collectors' and the one a listener is added on. Under this
  // lock each reads the value of that moment and sends it, so an older value never follows a newer one.
  private let liveLock = NSLock()
  /// The same for the connections and the current call: a listener's first value and a change are read and
  /// sent under it, so an older value never follows a newer one. It may be taken again by the same thread.
  private let stateLock = NSRecursiveLock()

  public func definition() -> ModuleDefinition {
    Name("LokalCalling")
    Events(
      connectionsChangeEvent,
      callingEvent, currentCallChangeEvent, callStateChangeEvent, callerChangeEvent, callReleasedEvent,
      openedForCallEvent, backendMessageEvent, callSummaryEvent, liveCallQualityChangeEvent, liveProviderStatsChangeEvent
    )

    OnCreate {
      self.calls.attach { [weak self] event, body in
        guard let self else { return }
        self.sendEvent(event, body.toDictionary(appContext: self.appContext))
      }
      self.startConnections()
      self.startCallEvents()
      self.startCurrentCall()
      self.startCallNumbers()
    }

    // JS went away, for example on a reload.
    OnDestroy {
      self.stopConnections()
      self.stopCallEvents()
      self.calls.stop()
    }

    // The Calling SDK's version.
    Function("sdkVersion") { () -> String in
      LokalCallingSdk.shared.configurableProviders().callingSdkVersion
    }

    Function("providerStatus") { () -> ProviderStatusReportRecord in
      LokalCallingSdk.shared.providerStatus().toBridgeRecord()
    }
    Function("configurableProviders") { () -> ConfigurableProvidersRecord in
      LokalCallingSdk.shared.configurableProviders().toBridgeRecord()
    }
    Function("providerStatusJson") { () -> String in
      LokalCallingSdk.shared.providerStatus().toJson()
    }
    Function("configurableProvidersJson") { () -> String in
      LokalCallingSdk.shared.configurableProviders().toJson()
    }

    // Permissions are Core's: LokalCore.requestPermission in JS.
    Function("canRingInBackground") { () -> Bool in
      LokalCallingSdk.shared.canRingInBackground
    }

    Function("options") { () -> CallingOptionsRecord in
      LokalCallingSdk.shared.options.toBridgeRecord()
    }
    Function("configure") { (changes: OptionsChangesRecord) in
      changes.apply()
    }

    AsyncFunction("connect") { (forceFetchConfig: Bool) async throws -> ConnectResultRecord in
      try await LokalCallingSdk.shared.connect(forceFetchConfig: forceFetchConfig).toBridgeRecord()
    }
    AsyncFunction("disconnect") { (code: String) async throws -> CommandResultRecord in
      guard let provider = CallingProvider.companion.fromCode(code: code) else {
        throw UnknownCallingProviderException(code)
      }
      return try await LokalCallingSdk.shared.disconnect(provider: provider).toBridgeRecord()
    }
    Function("shutdown") {
      LokalCallingSdk.shared.shutdown()
    }

    // A push the app's JS received. True when it's a calling push, which the SDK then handles.
    Function("handlePush") { (data: [String: String]) -> Bool in
      LokalCallingSdk.shared.handlePush(data: data)
    }

    Function("connections") { () -> [String: ProviderConnectionRecord] in
      connectionRecords(LokalCallingSdk.shared.connections.value)
    }

    // Only while JS listens: the SDK keeps the backend's messages that come before anyone does, for its first
    // listener. Collecting earlier would take them and hand them to no one.
    OnStartObserving(backendMessageEvent) {
      self.startBackendMessages()
    }

    OnStopObserving(backendMessageEvent) {
      self.stopBackendMessages()
    }

    // A finished call's summary and the call in progress's numbers, as the SDK's own JSON text, as on Android.
    Function("liveCallQuality") { () -> String? in
      LokalCallingSdk.shared.liveCallQuality.value?.toJson()
    }

    OnStartObserving(liveCallQualityChangeEvent) {
      self.sendLiveQuality()
    }

    // The provider's own numbers of the call in progress, as JSON text. Their keys differ by provider.
    Function("liveProviderStats") { () -> String? in
      LokalCallingSdk.shared.liveProviderStatsJson.value
    }

    OnStartObserving(liveProviderStatsChangeEvent) {
      self.sendLiveStats()
    }

    OnStartObserving(connectionsChangeEvent) {
      self.sendConnections()
    }

    // Calls. JS holds handle IDs; the registry maps them to the SDK's handles and sends their state and caller.
    // The call data as JSON text (Core's bridgeJsonText), as on Android.
    Function("call") { (callDataJson: String) -> CallHandleRecord in
      let handle: any CallHandle
      do {
        handle = try LokalCallingSdk.shared.call(callDataJson: callDataJson)
      } catch {
        throw InvalidCallDataException(error.localizedDescription)
      }
      return try self.calls.record(handle)
    }
    Function("currentCall") { () -> CallHandleRecord? in
      try LokalCallingSdk.shared.currentCall.value.map { try self.calls.record($0) }
    }

    AsyncFunction("accept") { (id: String) async throws -> CommandResultRecord in
      try await self.command(id) { try await $0.accept() }
    }
    AsyncFunction("reject") { (id: String) async throws -> CommandResultRecord in
      try await self.command(id) { try await $0.reject() }
    }
    AsyncFunction("hangup") { (id: String) async throws -> CommandResultRecord in
      try await self.command(id) { try await $0.hangup() }
    }
    AsyncFunction("setMuted") { (id: String, muted: Bool) async throws -> CommandResultRecord in
      try await self.command(id) { try await $0.microphone.setMuted(muted: muted) }
    }
    AsyncFunction("toggleMute") { (id: String) async throws -> CommandResultRecord in
      try await self.command(id) { try await $0.microphone.toggle() }
    }
    AsyncFunction("selectAudioRoute") { (id: String, route: String) async throws -> CommandResultRecord in
      guard let audioRoute = AudioRoute.allCases.first(where: { $0.name == route }) else {
        throw UnknownAudioRouteException(route)
      }
      return try await self.command(id) { try await $0.audio.select(route: audioRoute) }
    }

    OnStartObserving(currentCallChangeEvent) {
      self.sendCurrentCall()
    }
  }

  // Keep collectors alive through listener churn during JS Reload; OnDestroy owns their cleanup.
  private func startConnections() {
    guard self.connectionsTask == nil else { return }
    self.connectionsTask = Task { [weak self] in
      // Each change sends the connections as they are now, not the value handed here: see `stateLock`.
      for await _ in LokalCallingSdk.shared.connections {
        guard let self else { return }
        self.sendConnections()
      }
    }
  }

  /// Sends the connections as they are now.
  private func sendConnections() {
    stateLock.withLock { () -> Void in
      let record = ConnectionsChangeRecord()
      record.connections = connectionRecords(LokalCallingSdk.shared.connections.value)
      self.sendEvent(connectionsChangeEvent, record.toDictionary(appContext: self.appContext))
    }
  }

  private func startCallEvents() {
    guard self.eventsTask == nil else { return }
    self.eventsTask = Task { [weak self] in
      for await event in LokalCallingSdk.shared.events {
        guard let self else { return }
        do {
          _ = try self.calls.record(event.handle) { handle in
            self.sendEvent(callingEvent, event.toBridgeRecord(handle: handle).toDictionary(appContext: self.appContext))
          }
        } catch {
          self.reportNotSent("a \(type(of: event)) event, callId=\(event.handle.context.callId)", error)
        }
        // Sent or not, the call's summary need not wait any longer.
        switch onEnum(of: event) {
        case .callEnded, .callFailed:
          self.endedCalls.add(event.handle.context.callId)
        default:
          break
        }
      }
    }
  }

  private func startCallNumbers() {
    if self.summariesTask == nil {
      self.summariesTask = Task { [weak self] in
        for await summary in LokalCallingSdk.shared.callSummaries {
          guard let self else { return }
          await self.waitForLastEvent(of: summary.callId)
          if Task.isCancelled { return }
          var record = JsonTextRecord()
          record.json = summary.toJson()
          self.sendEvent(callSummaryEvent, record.toDictionary(appContext: self.appContext))
        }
      }
    }
    if self.liveQualityTask == nil {
      self.liveQualityTask = Task { [weak self] in
        for await _ in LokalCallingSdk.shared.liveCallQuality {
          guard let self else { return }
          self.sendLiveQuality()
        }
      }
    }
    if self.liveStatsTask == nil {
      self.liveStatsTask = Task { [weak self] in
        // As JSON text: Swift can't read the SDK's JsonObject when a value is a list.
        for await _ in LokalCallingSdk.shared.liveProviderStatsJson {
          guard let self else { return }
          self.sendLiveStats()
        }
      }
    }
  }

  /// Waits until the call's last event went to JS: the events have their own task, so nothing else keeps a summary
  /// behind it. A summary whose event never comes, as when JS reloaded between the two, is sent after the wait.
  private func waitForLastEvent(of callId: String) async {
    var waited: UInt64 = 0
    while !self.endedCalls.take(callId), waited < lastEventWaitMillis {
      do {
        try await Task.sleep(nanoseconds: lastEventPollMillis * 1_000_000)
      } catch {
        // Cancelled: JS went away.
        return
      }
      waited += lastEventPollMillis
    }
  }

  /// Sends the provider's own numbers as they are now.
  private func sendLiveStats() {
    liveLock.withLock { () -> Void in
      var record = JsonTextRecord()
      record.json = LokalCallingSdk.shared.liveProviderStatsJson.value
      self.sendEvent(liveProviderStatsChangeEvent, record.toDictionary(appContext: self.appContext))
    }
  }

  /// Sends the call's numbers as they are now.
  private func sendLiveQuality() {
    liveLock.withLock { () -> Void in
      var record = JsonTextRecord()
      record.json = LokalCallingSdk.shared.liveCallQuality.value?.toJson()
      self.sendEvent(liveCallQualityChangeEvent, record.toDictionary(appContext: self.appContext))
    }
  }

  private func startCurrentCall() {
    guard self.currentCallTask == nil else { return }
    self.currentCallTask = Task { [weak self] in
      for await _ in LokalCallingSdk.shared.currentCall {
        guard let self else { return }
        self.sendCurrentCall()
      }
    }
  }

  /// Sends the current call as it is now. A call JS hasn't seen is watched only once it's sent.
  private func sendCurrentCall() {
    stateLock.withLock { () -> Void in self.sendCurrentCallLocked(LokalCallingSdk.shared.currentCall.value) }
  }

  private func sendCurrentCallLocked(_ call: (any CallHandle)?) {
    let record = CurrentCallChangeRecord()
    let send = { self.sendEvent(currentCallChangeEvent, record.toDictionary(appContext: self.appContext)) }
    if let call {
      do {
        _ = try self.calls.record(call) { record.call = $0; send() }
        return
      } catch {
        reportNotSent("the current call, callId=\(call.context.callId)", error)
      }
    }
    // No call, or its record couldn't be made: JS hears there's none.
    send()
  }

  /// Reports something JS didn't get, as it couldn't be turned into JS data. That shouldn't happen.
  private func reportNotSent(_ what: String, _ error: Error) {
    Log.shared.unexpected(event: "bridge_record_failed", keys: ["what": what, "error": "\(error)"], throwable: nil) {
      "Not sent to JS: \(what) couldn't be turned into JS data: \(error)"
    }
  }

  private func command(_ id: String, _ run: (any CallHandle) async throws -> CommandResult) async throws -> CommandResultRecord {
    guard let handle = calls.get(id) else { return calls.released(id) }
    return try await run(handle).toBridgeRecord()
  }

  private func startBackendMessages() {
    guard self.backendMessagesTask == nil else { return }
    self.backendMessagesTask = Task { [weak self] in
      for await message in LokalCallingSdk.shared.backendMessages {
        guard let self else { return }
        let record = BackendMessageRecord()
        record.provider = message.provider.code
        do {
          record.body = try BridgeJson.property("body", of: message) as? [String: Any] ?? [:]
        } catch {
          // Sent all the same, with no body, so the app hears of the message.
          record.body = [:]
          self.reportNotSent("a backend message's body, provider=\(message.provider.code)", error)
        }
        self.sendEvent(backendMessageEvent, record.toDictionary(appContext: self.appContext))
      }
    }
  }

  private func stopBackendMessages() {
    backendMessagesTask?.cancel()
    backendMessagesTask = nil
  }

  private func stopCallEvents() {
    eventsTask?.cancel()
    eventsTask = nil
    currentCallTask?.cancel()
    currentCallTask = nil
    summariesTask?.cancel()
    summariesTask = nil
    liveQualityTask?.cancel()
    liveQualityTask = nil
    liveStatsTask?.cancel()
    liveStatsTask = nil
    stopBackendMessages()
  }

  private func stopConnections() {
    connectionsTask?.cancel()
    connectionsTask = nil
  }
}
