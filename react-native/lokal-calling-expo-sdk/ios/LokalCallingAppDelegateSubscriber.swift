import LokalReactNativeCore

/// Calling's launch hook, through Core: gives the SDK its JS stand-in providers before any JS runs (`JsProviders`).
public final class LokalCallingAppDelegateSubscriber: LokalSdkAppDelegateSubscriber {
  public override func appDidLaunch() {
    JsProviders.shared.start()
  }
}
