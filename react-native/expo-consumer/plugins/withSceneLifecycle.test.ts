import assert from 'node:assert/strict';
import test from 'node:test';

import { adoptSceneLifecycle } from './withSceneLifecycle.ts';

const template = `@main
class AppDelegate: ExpoAppDelegate {
  var window: UIWindow?

  public override func application(
    _ application: UIApplication,
    didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
  ) -> Bool {
    reactNativeFactory = factory

#if os(iOS) || os(tvOS)
    window = UIWindow(frame: UIScreen.main.bounds)
    factory.startReactNative(
      withModuleName: "main",
      in: window,
      launchOptions: launchOptions)
#endif

    return super.application(application, didFinishLaunchingWithOptions: launchOptions)
  }
}
`;

test('the app delegate provides the factory and leaves the window to the scene delegate, once', () => {
  const adopted = adoptSceneLifecycle(template);
  assert.match(adopted, /class AppDelegate: ExpoAppDelegate, ExpoReactNativeFactoryProvider \{/);
  assert.doesNotMatch(adopted, /startReactNative|UIWindow\(frame/);
  assert.match(adopted, /reactNativeFactory = factory\n\n {4}\/\/ ExpoAppSceneDelegate makes the window and starts React Native in it\.\n\n {4}return super/);
  assert.equal(adoptSceneLifecycle(adopted), adopted);
  assert.throws(() => adoptSceneLifecycle('class AppDelegate: UIResponder {}'), /Expo 57's template/);
});
