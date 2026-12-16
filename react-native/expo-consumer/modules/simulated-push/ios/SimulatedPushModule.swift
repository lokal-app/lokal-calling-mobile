import ExpoModulesCore
import Foundation

public class SimulatedPushModule: Module {
  public func definition() -> ModuleDefinition {
    Name("SimulatedPush")
    Function("lastPush") { SimulatedPushData.read() }
  }
}

enum SimulatedPushData {
  private static let lock = NSLock()
  private static var latest: [String: String]?

  static func save(_ data: [String: String]) {
    lock.lock()
    defer { lock.unlock() }
    latest = data
  }

  static func read() -> [String: String]? {
    lock.lock()
    defer { lock.unlock() }
    return latest
  }
}
