import { withLokalSdk } from '@lokal-dev/react-native-core/plugin/build';
import { type ConfigPlugin, createRunOncePlugin, withAndroidColors, withAndroidManifest, withDangerousMod, withStringsXml } from 'expo/config-plugins';

import {
  CALLING_GRADLE_PLUGIN,
  CALLING_SDK_VERSION,
  type LokalCallingPluginProps,
  pkg,
  PROVIDERS_PROPERTY,
  readCallUrl,
  readNotification,
  readProviders,
} from './options';
import { addCallUrl, addNotificationColor, addNotificationStrings, copyNotificationIcon } from './android';

/**
 * Adds Calling to the app's one Kotlin project, which @lokal-dev/react-native-core holds. List that package first
 * in app.json's plugins. Core names Calling's settings plugin in the app's settings, which puts Calling's jar on the
 * settings classpath, where Core's host plugin finds Calling's hook and nests `calling { }` into `lokalSdkHost`. The
 * providers go to the project as a Gradle property; this package's kmp/lokal-sdk.gradle.kts reads it into that block.
 * Calling's hook adds its own iOS Info.plist keys, and the SDK its Android manifest entries. With callUrl, the SDK opens the app through that deep link for a call. With
 * notification, the app's Android resources restyle the SDK's call notifications: their texts, small icon and color.
 */
const withLokalCalling: ConfigPlugin<LokalCallingPluginProps | void> = (config, props) => {
  const providers = readProviders((props ?? {}).providers);
  const callUrl = readCallUrl((props ?? {}).callUrl);
  const notification = readNotification((props ?? {}).notification);
  config = withLokalSdk(config, {
    name: pkg.name,
    gradlePlugin: { id: CALLING_GRADLE_PLUGIN, version: CALLING_SDK_VERSION },
    properties: { [PROVIDERS_PROPERTY]: providers },
  });
  config = withAndroidManifest(config, (config) => {
    config.modResults = addCallUrl(config.modResults, callUrl);
    return config;
  });
  config = withStringsXml(config, (config) => {
    config.modResults = addNotificationStrings(config.modResults, notification?.strings ?? {});
    return config;
  });
  config = withAndroidColors(config, (config) => {
    config.modResults = addNotificationColor(config.modResults, notification?.color);
    return config;
  });
  return withDangerousMod(config, ['android', (config) => {
    copyNotificationIcon(config.modRequest.projectRoot, config.modRequest.platformProjectRoot, notification?.icon);
    return Promise.resolve(config);
  }]);
};

export = createRunOncePlugin(withLokalCalling, pkg.name, CALLING_SDK_VERSION);
