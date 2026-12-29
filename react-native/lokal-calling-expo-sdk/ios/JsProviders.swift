import ExpoModulesCore
import Foundation
import LokalReactNativeCore
import LokalSdkKmp

/// The SDK's connect request and credential providers, call step handler and call summary uploader, answered by JS through Core's
/// `JsQuestions`. The SDK may ask before JS runs: when a connection drops for good, later for a call push, and for a
/// call accepted from CallKit. Making the questions at launch (`LokalCallingAppDelegateSubscriber`) gives the SDK these
/// stand-ins; Core waits for JS's answer. Calling.ts answers the same keys.
final class JsProviders: @unchecked Sendable {
  static let shared = JsProviders()

  let connectRequests: JsQuestions
  let credentials: JsQuestions
  let steps: JsQuestions
  let uploads: JsQuestions

  // Until JS answers, and while it may, the SDK asks the stand-ins. When JS removes its function, the SDK has no
  // provider, as on Kotlin.
  private init() {
    let connectRequestStandIn = ConnectRequestStandIn()
    let credentialStandIn = CredentialStandIn()
    let stepStandIn = StepStandIn()
    let uploadStandIn = UploadStandIn()
    connectRequests = JsQuestions(key: "calling.connectRequest") { available in
      LokalCallingSdk.shared.setConnectRequestProvider(provider: available ? connectRequestStandIn : nil)
    }
    credentials = JsQuestions(key: "calling.credentials") { available in
      LokalCallingSdk.shared.setCredentialProvider(provider: available ? credentialStandIn : nil)
    }
    // The handler is optional, so this question is too: before JS runs, Core says whether the app's JS had a handler
    // when it last set or removed one. The stand-in is given only then: otherwise every accept would wait for a JS
    // function that never comes.
    steps = JsQuestions(key: "calling.callStep", optional: true) { available in
      LokalCallingSdk.shared.setCallStepHandler(handler: available ? stepStandIn : nil)
    }
    // Optional, as the step handler is. An app whose JS set an uploader keeps its summaries in a launch where JS
    // hasn't run yet, as for a call that woke the app; they wait for JS to set it again.
    uploads = JsQuestions(key: "calling.callSummaryUpload", optional: true) { available in
      LokalCallingSdk.shared.setCallSummaryUploader(uploader: available ? uploadStandIn : nil)
    }
  }

  /// At launch: making this object makes its questions, which give the SDK its stand-ins.
  func start() {}
}

/// SKIE shows Kotlin's suspend function to Swift implementers as `__connectRequest`, with a completion handler.
final class ConnectRequestStandIn: NSObject, ConnectRequestProvider {
  func __connectRequest(providers: ConfigurableProviders, completionHandler: @escaping @Sendable (ConnectRequest?, (any Error)?) -> Void) {
    JsProviders.shared.connectRequests.ask(payload: ["providers": providers.toBridgeRecord().toDictionary()]) { answer in
      do {
        guard let data = try answer.get() else { return completionHandler(nil, nil) }
        completionHandler(try ConnectRequest.companion.fromJson(text: BridgeJson.text(from: data)), nil)
      } catch {
        completionHandler(nil, error)
      }
    }
  }
}

final class CredentialStandIn: NSObject, CallingCredentialProvider {
  func __credentials(request: CredentialRequest, completionHandler: @escaping @Sendable (CredentialAnswer?, (any Error)?) -> Void) {
    let data: [String: Any]
    do {
      data = try BridgeJson.property("data", of: request) as? [String: Any] ?? [:]
    } catch {
      return completionHandler(nil, error)
    }
    JsProviders.shared.credentials.ask(payload: ["provider": request.provider.code, "data": data]) { answer in
      do {
        guard let data = try answer.get() else {
          throw JsAnswerError(message: "JS gave no credentials for \(request.provider.code).")
        }
        completionHandler(try CredentialAnswer.companion.fromJson(text: BridgeJson.text(from: data)), nil)
      } catch {
        completionHandler(nil, error)
      }
    }
  }
}

final class StepStandIn: NSObject, CallStepHandler {
  func __onStep(step: CallStep, completionHandler: @escaping @Sendable (StepAnswer?, (any Error)?) -> Void) {
    let payload: [String: Any]
    do {
      payload = [
        "kind": step.kind.name,
        "call": try step.call.toBridgeRecord().toDictionary(),
        "reason": step.reason?.name ?? NSNull(),
        "error": step.error?.toBridgeRecord().toDictionary() ?? NSNull(),
      ]
    } catch {
      return completionHandler(nil, error)
    }
    JsProviders.shared.steps.ask(payload: payload) { answer in
      do {
        switch try answer.get()?["answer"] as? String {
        case "go": completionHandler(.go, nil)
        case "stop": completionHandler(.stop, nil)
        case let other:
          throw JsAnswerError(message: "JS answered the \(step.kind.name) step with \(other ?? "nothing"), not 'go' or 'stop'.")
        }
      } catch {
        completionHandler(nil, error)
      }
    }
  }
}

final class UploadStandIn: NSObject, CallSummaryUploader {
  func __upload(summaryJson: String, completionHandler: @escaping @Sendable (CallSummaryUpload?, (any Error)?) -> Void) {
    JsProviders.shared.uploads.ask(payload: ["json": summaryJson]) { answer in
      do {
        switch try answer.get()?["answer"] as? String {
        case "sent": completionHandler(.sent, nil)
        case "try_later": completionHandler(.tryLater, nil)
        case "give_up": completionHandler(.giveUp, nil)
        case let other:
          // The SDK takes a throw as try later.
          throw JsAnswerError(message: "JS answered a call summary upload with \(other ?? "nothing"), not 'sent', 'try_later' or 'give_up'.")
        }
      } catch {
        completionHandler(nil, error)
      }
    }
  }
}
