import ExpoModulesCore
import LokalSdkKmp
import UserNotifications

/// Test only. A simulator takes no VoIP pushes, so the device relay sends the call push with `xcrun simctl push`, as a
/// regular notification carrying the same `lokal_calling` entry. This hands it to the SDK natively, as an app's PushKit
/// code would: when it arrives with the app in front, or when the user opens it. It's the CMP demo's debug path.
public final class SimulatedPushAppDelegateSubscriber: ExpoAppDelegateSubscriber, UNUserNotificationCenterDelegate {
  public func application(
    _ application: UIApplication,
    didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
  ) -> Bool {
    let center = UNUserNotificationCenter.current()
    // Set before launch ends, so a tap that opened the app still reaches didReceive.
    center.delegate = self
    center.requestAuthorization(options: [.alert, .sound]) { granted, error in
      NSLog("SimulatedPush: notifications allowed=\(granted) error=\(String(describing: error))")
    }
    return true
  }

  public func userNotificationCenter(
    _ center: UNUserNotificationCenter,
    willPresent notification: UNNotification,
    withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
  ) {
    // A calling push needs no banner: the call rings in the app.
    completionHandler(handle(notification) ? [] : [.banner, .sound])
  }

  public func userNotificationCenter(
    _ center: UNUserNotificationCenter,
    didReceive response: UNNotificationResponse,
    withCompletionHandler completionHandler: @escaping () -> Void
  ) {
    _ = handle(response.notification)
    completionHandler()
  }

  private func handle(_ notification: UNNotification) -> Bool {
    let data = notification.request.content.userInfo.reduce(into: [String: String]()) { entries, entry in
      if let key = entry.key as? String, let value = entry.value as? String { entries[key] = value }
    }
    if data["lokal_calling"] != nil { SimulatedPushData.save(data) }
    let handled = LokalCallingSdk.shared.handlePush(data: data)
    NSLog("SimulatedPush: handlePush(\(data)) = \(handled)")
    return handled
  }
}
