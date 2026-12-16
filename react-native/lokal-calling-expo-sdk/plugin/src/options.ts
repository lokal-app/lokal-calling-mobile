import fs from 'fs';
import path from 'path';

import { type DeepLink, readDeepLink } from '@lokal-dev/react-native-core/plugin/build';

/** Options from app.json. Checked at runtime, so typed as unknown. */
export type LokalCallingPluginProps = {
  providers: unknown;
  callUrl?: unknown;
  notification?: unknown;
};

/** app.json's notification, as Android resources: the accent color, the small icon's file, and texts by resource name. */
export type NotificationStyle = { color?: string; icon?: string; strings: Record<string, string> };

/** app.json's callUrl, split for the Android manifest. */
export type CallUrl = DeepLink;

type PackageJson = { name: string; version?: unknown };

/** This package's folder. Compiled to plugin/build, at the same depth as plugin/src. */
export const PACKAGE_DIR = path.resolve(__dirname, '..', '..');

export const pkg: PackageJson = JSON.parse(fs.readFileSync(path.join(PACKAGE_DIR, 'package.json'), 'utf8'));

/**
 * The Calling SDK version this package builds against: its runtime and its Gradle plugin. It is the package's own
 * version: the two are released together.
 */
export const CALLING_SDK_VERSION = requireCallingSdkVersion(pkg);

/** Calling's Gradle plugin. The app's Kotlin project, from @lokal-dev/react-native-core, applies it. */
export const CALLING_GRADLE_PLUGIN = 'com.lokalapps.sdk.calling.settings';

/**
 * The Gradle property that carries app.json's providers to the app's Kotlin project. This package's
 * kmp/lokal-sdk.gradle.kts reads it and sets Calling's DSL.
 */
export const PROVIDERS_PROPERTY = 'lokalCallingProviders';

export function requireCallingSdkVersion(packageJson: PackageJson | undefined): string {
  const version = packageJson?.version;
  if (typeof version !== 'string' || !version.trim()) {
    throw new Error('withLokalCalling: package.json must declare a version.');
  }
  return version.trim();
}

/**
 * app.json's providers, as the Gradle property's value: codes separated by commas. Required, as in Calling's Gradle
 * DSL, where no providers means none. Only the shape is checked here. The Kotlin file checks the codes against
 * Calling's Gradle plugin.
 */
export function readProviders(value: unknown): string {
  if (!Array.isArray(value) || value.length === 0) {
    throw new Error('withLokalCalling: providers must be a list of provider codes, such as ["agora"].');
  }
  return value
    .map((provider: unknown, index) => {
      if (typeof provider !== 'string' || !/^[A-Za-z0-9_-]+$/.test(provider.trim())) {
        throw new Error(`withLokalCalling: providers[${index}] must be a provider code, such as "agora".`);
      }
      return provider.trim();
    })
    .join(',');
}

/**
 * app.json's callUrl, the deep link the SDK opens for a call on Android, such as "myapp://call". Optional: without
 * it, the SDK opens the app's launch activity with no call ID. Core reads it: lowercase, and no query, since the SDK
 * adds `call_id`.
 */
export function readCallUrl(value: unknown): CallUrl | undefined {
  return readDeepLink(value, 'withLokalCalling: callUrl');
}

/**
 * app.json's notification texts, by group and key, as the SDK's string resources. Not Answer, Decline or Hang up: Android's
 * call style shows its own, in the phone's language.
 */
export const NOTIFICATION_STRINGS: Record<string, Record<string, string>> = {
  ongoing: {
    title: 'lokal_calling_notification_title',
    text: 'lokal_calling_notification_text',
    channelName: 'lokal_calling_channel_name',
  },
  incoming: {
    title: 'lokal_calling_incoming_title',
    unknownCaller: 'lokal_calling_incoming_unknown_caller',
    channelName: 'lokal_calling_incoming_channel_name',
  },
};

const ICON_TYPES = ['.png', '.webp', '.xml'];

/**
 * app.json's notification, Android only: `color` (#RRGGBB or #AARRGGBB), `icon` (the small icon: a white shape on
 * transparent, as .png, .webp or a vector .xml, relative to the project), and texts under `ongoing` and `incoming`.
 * Optional, as is each part. Unknown keys are refused, so a typo doesn't pass silently.
 */
export function readNotification(value: unknown): NotificationStyle | undefined {
  if (value === undefined) return undefined;
  const where = 'withLokalCalling: notification';
  const style = record(value, where);
  known(style, ['color', 'icon', ...Object.keys(NOTIFICATION_STRINGS)], where);
  const result: NotificationStyle = { strings: {} };
  if (style.color !== undefined) {
    if (typeof style.color !== 'string' || !/^#([0-9a-fA-F]{6}|[0-9a-fA-F]{8})$/.test(style.color)) {
      throw new Error(`${where}.color must be a color such as "#1E88E5" or "#FF1E88E5".`);
    }
    result.color = style.color;
  }
  if (style.icon !== undefined) {
    if (typeof style.icon !== 'string' || !ICON_TYPES.includes(path.extname(style.icon).toLowerCase())) {
      throw new Error(`${where}.icon must be a file path ending in ${ICON_TYPES.join(', ')}.`);
    }
    result.icon = style.icon;
  }
  for (const [group, names] of Object.entries(NOTIFICATION_STRINGS)) {
    if (style[group] === undefined) continue;
    const texts = record(style[group], `${where}.${group}`);
    known(texts, Object.keys(names), `${where}.${group}`);
    for (const [key, text] of Object.entries(texts)) {
      if (typeof text !== 'string' || !text.trim()) throw new Error(`${where}.${group}.${key} must be a text.`);
      result.strings[names[key]] = text;
    }
  }
  return result;
}

function record(value: unknown, where: string): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) throw new Error(`${where} must be an object.`);
  return value as Record<string, unknown>;
}

function known(value: Record<string, unknown>, keys: string[], where: string): void {
  const unknown = Object.keys(value).filter((key) => !keys.includes(key));
  if (unknown.length) throw new Error(`${where} has unknown keys: ${unknown.join(', ')}. Known: ${keys.join(', ')}.`);
}
