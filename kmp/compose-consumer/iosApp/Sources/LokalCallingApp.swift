import SwiftUI
import UserNotifications
#if DEBUG
import PushKit
#endif
import LokalCallingSDKDemo

@main
struct LokalCallingApp: App {
    @UIApplicationDelegateAdaptor private var delegate: AppDelegate
    @Environment(\.scenePhase) private var scenePhase
    var body: some Scene {
        WindowGroup {
            CallingView(controller: delegate.session.controller).ignoresSafeArea()
                .onChange(of: scenePhase) { phase in
                    // Back in the app, for example from Settings: the permissions may have changed there.
                    if phase == .active { delegate.session.controller.onForeground() }
                    if phase == .background {
                        // tools can call the moment this shows: iOS suspends the app a few seconds later.
                        print("LokalCallingDemo app: in the background")
                        #if DEBUG
                        // Keeps the app running about 30 s more, so a call can test CallKit without a VoIP push.
                        var task = UIBackgroundTaskIdentifier.invalid
                        task = UIApplication.shared.beginBackgroundTask { UIApplication.shared.endBackgroundTask(task) }
                        #endif
                        delegate.session.controller.onBackground()
                    }
                }
        }
    }
}
/** Owns the calling session for the whole process, so a push that opens the app finds the SDK set up. */
final class AppDelegate: NSObject, UIApplicationDelegate {
    let session = CallingSession()
    #if DEBUG
    let voip = PKPushRegistry(queue: .main)
    #endif
    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        #if DEBUG
        keepConsoleWithoutTerminal()
        startSimulatedPushes()
        startVoipPushes()
        #endif
        return true
    }
}
final class CallingSession: ObservableObject {
    lazy var controller = MainViewControllerKt.makeController()
    init() {
        // After a restart, for example when a call push opened the app, the SDK connects as the last connected user,
        // with the users added in the app and each user's partner.
        let saved = UserDefaults.standard
        #if DEBUG
        // `--calling-save-user <id>` stands in for a login, so tools can prepare a closed app for a push (H13).
        let arguments = ProcessInfo.processInfo.arguments
        if let flag = arguments.firstIndex(of: "--calling-save-user"), arguments.indices.contains(flag + 1) {
            saved.set(arguments[flag + 1], forKey: "last_user")
        }
        #endif
        controller.restoreUsers(saved: saved.string(forKey: "users"))
        controller.onUsersChanged = { saved.set($0, forKey: "users") }
        controller.restoreProvider(saved: saved.string(forKey: "provider"))
        controller.onProviderChanged = { saved.set($0, forKey: "provider") }
        controller.restoreUser(userId: saved.string(forKey: "last_user"))
        controller.onUserConnected = { saved.set($0, forKey: "last_user") }
        #if DEBUG
        if arguments.contains("--calling-smoke"), let flag = arguments.firstIndex(of: "--calling-smoke-user"),
           arguments.indices.contains(flag + 1) {
            // `--calling-smoke-e10` runs test E10 (shut down mid-call, then call again at once) instead.
            if arguments.contains("--calling-smoke-e10") {
                MainViewControllerKt.startShutdownTest(controller: controller, userId: arguments[flag + 1])
            } else {
                MainViewControllerKt.startDeviceSmokeTest(controller: controller, userId: arguments[flag + 1])
            }
        }
        #endif
    }
    deinit { controller.dispose() }
}
struct CallingView: UIViewControllerRepresentable {
    let controller: CallController
    func makeUIViewController(context: Context) -> UIViewController { MainViewControllerKt.MainViewController(controller: controller) }
    func updateUIViewController(_ viewController: UIViewController, context: Context) {}
}

#if DEBUG
/**
 * Stands in for the app's push service in debug builds, like Android's SimulatedPushReceiver: tools/simulate_push.py
 * sends the backend's push to the simulator with `xcrun simctl push`, and its `lokal_calling` entry goes to the SDK.
 * It covers a push that reaches the running app, and one the user opens from the notification. Waking a closed
 * iPhone by itself needs a VoIP push: see the PushKit delegate below.
 */
extension AppDelegate: UNUserNotificationCenterDelegate {
    func startSimulatedPushes() {
        UNUserNotificationCenter.current().delegate = self
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }
    }

    /** The app is in front: the SDK takes the push and the app's own screen rings, so nothing is shown. */
    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        completionHandler(handle(notification.request.content.userInfo) ? [] : [.banner, .sound])
    }

    /** The user opened the notification: the SDK connects and rings, if the call is still ringing. */
    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
                                withCompletionHandler completionHandler: @escaping () -> Void) {
        handle(response.notification.request.content.userInfo)
        completionHandler()
    }

    /** Hands the push's string entries to the SDK, as a push service would. True when it's the SDK's. */
    @discardableResult private func handle(_ userInfo: [AnyHashable: Any]) -> Bool {
        let data = userInfo.reduce(into: [String: String]()) { entries, entry in
            if let key = entry.key as? String, let value = entry.value as? String { entries[key] = value }
        }
        return LokalCallingSdk.shared.handlePush(data: data)
    }
}
#endif

#if DEBUG
/**
 * Real VoIP pushes, for testing the SDK's PushKit path in debug builds only; a real app owns this (see the SDK
 * README). The token is printed for tools/simulate_push.py's `apns:` target. Needs a build signed with a paid team
 * and the push entitlement (see the demo README, "Real VoIP pushes"); otherwise PushKit gives no token and nothing else changes.
 */
extension AppDelegate: PKPushRegistryDelegate {
    /**
     * Started by iOS, for example by a VoIP push, the app has no console: its output goes to Documents/console.log,
     * which tools read with `devicectl device copy from`. Started from devicectl or Xcode, nothing changes.
     */
    func keepConsoleWithoutTerminal() {
        guard isatty(STDOUT_FILENO) == 0,
              let documents = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first else { return }
        let fd = open(documents.appendingPathComponent("console.log").path, O_WRONLY | O_CREAT | O_APPEND, 0o644)
        guard fd >= 0 else { return }
        dup2(fd, STDOUT_FILENO)
        dup2(fd, STDERR_FILENO)
        setvbuf(stdout, nil, _IOLBF, 0)
        print("LokalCallingDemo app: started without a console, \(Date())")
    }

    func startVoipPushes() {
        voip.delegate = self
        voip.desiredPushTypes = [.voIP]
    }

    func pushRegistry(_ registry: PKPushRegistry, didUpdate credentials: PKPushCredentials, for type: PKPushType) {
        print("LokalCallingDemo VoIP token: \(credentials.token.map { String(format: "%02x", $0) }.joined())")
    }

    func pushRegistry(_ registry: PKPushRegistry, didReceiveIncomingPushWith payload: PKPushPayload,
                      for type: PKPushType, completion: @escaping () -> Void) {
        let data = payload.dictionaryPayload.reduce(into: [String: String]()) { entries, entry in
            if let key = entry.key as? String, let value = entry.value as? String { entries[key] = value }
        }
        print("LokalCallingDemo VoIP push: \(data)")
        // Shows the call in CallKit before it returns, as iOS requires.
        _ = LokalCallingSdk.shared.handlePush(data: data)
        completion()
    }
}
#endif
