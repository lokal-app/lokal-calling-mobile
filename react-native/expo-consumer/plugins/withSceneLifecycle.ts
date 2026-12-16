import { withAppDelegate, withInfoPlist, type ConfigPlugin } from 'expo/config-plugins.js';

/**
 * iOS 27 stops an app at launch unless it uses the scene life cycle. Expo 57 has the scene delegate,
 * `ExpoAppSceneDelegate` (Objective-C name `EXExpoAppSceneDelegate`), but its app template doesn't use it yet.
 * This names it in Info.plist, and lets the scene delegate start React Native instead of the app delegate.
 */
const withSceneLifecycle: ConfigPlugin = (config) => {
  config = withInfoPlist(config, (config) => {
    config.modResults.UIApplicationSceneManifest = {
      UIApplicationSupportsMultipleScenes: false,
      UISceneConfigurations: {
        UIWindowSceneSessionRoleApplication: [
          { UISceneConfigurationName: 'Default Configuration', UISceneDelegateClassName: 'EXExpoAppSceneDelegate' },
        ],
      },
    };
    return config;
  });
  return withAppDelegate(config, (config) => {
    config.modResults.contents = adoptSceneLifecycle(config.modResults.contents);
    return config;
  });
};

/** The app delegate provides the React Native factory, and no longer makes the window or starts React Native. */
export function adoptSceneLifecycle(source: string): string {
  if (source.includes('ExpoReactNativeFactoryProvider')) return source;
  const declaration = 'class AppDelegate: ExpoAppDelegate {';
  const start = /\n#if os\(iOS\) \|\| os\(tvOS\)\n {4}window = UIWindow\(frame: UIScreen\.main\.bounds\)\n {4}factory\.startReactNative\([\s\S]*?\)\n#endif\n/;
  if (!source.includes(declaration) || !start.test(source)) {
    throw new Error("withSceneLifecycle: AppDelegate.swift doesn't look like Expo 57's template; update the plugin.");
  }
  return source
    .replace(declaration, 'class AppDelegate: ExpoAppDelegate, ExpoReactNativeFactoryProvider {')
    .replace(start, '\n    // ExpoAppSceneDelegate makes the window and starts React Native in it.\n');
}

export default withSceneLifecycle;
