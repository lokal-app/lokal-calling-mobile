import ExpoModulesCore
import Foundation
import LokalReactNativeCore
import LokalSdkKmp

let callStateChangeEvent = "onCallStateChange"
let callerChangeEvent = "onCallerChange"
let callReleasedEvent = "onCallReleased"

/// The calls JS knows, by handle ID, in Core's `JsObjects`. While a call is live, its state and caller go to JS as
/// events. Once it has ended and it's no longer `currentCall`, the registry lets it go, and tells JS to drop its object.
final class CallRegistry: @unchecked Sendable {
  private let lock = NSLock()
  private var sender: ((String, Record) -> Void)?
  private let handles = JsObjects<any CallHandle>()
  /// Calls that ended, waiting to stop being the current call.
  private var finished: Set<String> = []
  private var currentCallTask: Task<Void, Never>?
  private var watchers: [String: [Task<Void, Never>]] = [:]
  /// JS went away: nothing is watched any more.
  private var stopped = false

  init() {
    let currentCallTask = Task { [weak self] in
      for await _ in LokalCallingSdk.shared.currentCall {
        self?.releaseFinished()
      }
    }
    lock.withLock { self.currentCallTask = currentCallTask }
  }

  /// How events reach JS: the module sets it once it's created.
  func attach(send: @escaping (String, Record) -> Void) {
    lock.withLock { sender = send }
  }

  /// Stops watching every call, when JS goes away.
  func stop() {
    let tasks = lock.withLock { () -> [Task<Void, Never>] in
      let tasks = watchers.values.flatMap { $0 } + [currentCallTask].compactMap { $0 }
      watchers = [:]
      currentCallTask = nil
      stopped = true
      return tasks
    }
    tasks.forEach { $0.cancel() }
  }

  /// The handle as JS first gets it, registered on first sight. `send` hands it to JS. A new handle is watched only
  /// after that, so its changes and its release reach JS after the handle itself: a call that ended at once is
  /// otherwise released before JS has it.
  func record(_ handle: any CallHandle, send: (CallHandleRecord) -> Void = { _ in }) throws -> CallHandleRecord {
    var isNew = false
    let record = CallHandleRecord()
    record.id = handles.id(of: handle) { _ in isNew = true }
    record.context = try handle.context.toBridgeRecord()
    record.state = handle.state.value.toBridgeRecord()
    record.caller = handle.caller.value.toBridgeRecord()
    send(record)
    if isNew { watch(record.id, handle) }
    return record
  }

  /// Nil once the call has ended and the registry let it go.
  func get(_ id: String) -> (any CallHandle)? {
    handles.get(id)
  }

  /// A command on a call the registry let go: it ended, so the command can't apply, as the SDK says for any ended call.
  func released(_ id: String) -> CommandResultRecord {
    let error = CallingErrorRecord()
    error.code = CallingErrorCode.invalidState.name
    error.message = "The call has ended, and its handle \(id) was released."
    let record = CommandResultRecord()
    record.type = "rejected"
    record.error = error
    return record
  }

  private func watch(_ id: String, _ handle: any CallHandle) {
    let callerTask = Task { [weak self] in
      for await caller in handle.caller {
        let record = CallerChangeRecord()
        record.handle = id
        record.caller = caller.toBridgeRecord()
        self?.send(callerChangeEvent, record)
      }
    }
    let stateTask = Task { [weak self] in
      for await state in handle.state {
        let record = CallStateChangeRecord()
        record.handle = id
        record.state = state.toBridgeRecord()
        self?.send(callStateChangeEvent, record)
        if state.status.isFinished { break }
      }
      callerTask.cancel()
      guard let self, !Task.isCancelled else { return }
      _ = self.lock.withLock { self.finished.insert(id) }
      self.releaseFinished()
    }
    // A call that ended at once may already be released; its tasks are done then.
    let live = handles.get(id) != nil
    // `stop()` may have run while these tasks were being made: it didn't see them, so they're cancelled here.
    let kept = lock.withLock { () -> Bool in
      if stopped { return false }
      if live { watchers[id] = [callerTask, stateTask] }
      return true
    }
    if !kept {
      callerTask.cancel()
      stateTask.cancel()
    }
  }

  private func send(_ event: String, _ body: Record) {
    lock.withLock { sender }?(event, body)
  }

  private func releaseFinished() {
    let released = lock.withLock { () -> [String] in
      // Read under the lock, as a call joins `finished` under it: read before, it could be an older call's, and
      // the call that is current now would be released.
      let current = LokalCallingSdk.shared.currentCall.value
      let released = finished.filter { id in
        guard let handle = handles.get(id) else { return true }
        return current.map { ObjectIdentifier($0) != ObjectIdentifier(handle) } ?? true
      }
      for id in released {
        finished.remove(id)
        handles.release(id)
        watchers.removeValue(forKey: id)
      }
      return Array(released)
    }
    for id in released {
      let record = CallReleasedRecord()
      record.handle = id
      send(callReleasedEvent, record)
    }
  }
}
