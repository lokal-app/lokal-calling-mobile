import fs from 'fs';
import path from 'path';

import { setDeepLink } from '@lokal-dev/react-native-core/plugin/build';
import { AndroidConfig } from 'expo/config-plugins';

import { type CallUrl, NOTIFICATION_STRINGS } from './options';

/** The manifest meta-data the Calling SDK reads the app's call deep link from. */
export const CALL_URL_KEY = 'com.lokalapps.sdk.calling.CALL_URL';

/**
 * Names the app's call deep link for the SDK, and lets the main activity open it, through Core's `setDeepLink`. The
 * SDK opens `<callUrl>?call_id=<id>` from the call notification, its full-screen alert and Answer. React Native's
 * Linking reads it as the app's URL.
 */
export function addCallUrl(manifest: AndroidConfig.Manifest.AndroidManifest, url?: CallUrl): AndroidConfig.Manifest.AndroidManifest {
  return setDeepLink(manifest, CALL_URL_KEY, url);
}

/** The SDK's notification resources an app replaces: its small icon and its accent color. */
export const NOTIFICATION_ICON = 'lokal_calling_ic_call';
export const NOTIFICATION_COLOR = 'lokal_calling_notification_color';

/**
 * Adds app.json's notification texts to the app's strings.xml, replacing the SDK's. Removes the ones app.json no longer
 * sets, so the SDK's come back without a clean prebuild.
 */
export function addNotificationStrings(xml: AndroidConfig.Resources.ResourceXML, strings: Record<string, string>): AndroidConfig.Resources.ResourceXML {
  for (const names of Object.values(NOTIFICATION_STRINGS)) {
    for (const name of Object.values(names)) if (!(name in strings)) AndroidConfig.Strings.removeStringItem(name, xml);
  }
  const items = Object.entries(strings).map(([name, value]) => AndroidConfig.Resources.buildResourceItem({ name, value }));
  return items.length ? AndroidConfig.Strings.setStringItem(items, xml) : xml;
}

/** Adds app.json's notification color to the app's colors.xml, replacing the SDK's, or removes it once app.json has none. */
export function addNotificationColor(xml: AndroidConfig.Resources.ResourceXML, color?: string): AndroidConfig.Resources.ResourceXML {
  if (!color) return AndroidConfig.Colors.removeColorItem(NOTIFICATION_COLOR, xml);
  return AndroidConfig.Colors.setColorItem(AndroidConfig.Resources.buildResourceItem({ name: NOTIFICATION_COLOR, value: color }), xml);
}

/**
 * Copies app.json's notification icon into the app's drawables, under the SDK's name, so it replaces the SDK's. Removes
 * an earlier copy with another file type, as Android refuses two drawables of one name.
 */
export function copyNotificationIcon(projectRoot: string, androidRoot: string, icon?: string): void {
  const drawables = path.join(androidRoot, 'app', 'src', 'main', 'res', 'drawable');
  for (const type of ['.png', '.webp', '.xml']) fs.rmSync(path.join(drawables, NOTIFICATION_ICON + type), { force: true });
  if (!icon) return;
  const source = path.resolve(projectRoot, icon);
  if (!fs.existsSync(source)) throw new Error(`withLokalCalling: notification.icon ${icon} doesn't exist.`);
  fs.mkdirSync(drawables, { recursive: true });
  fs.copyFileSync(source, path.join(drawables, NOTIFICATION_ICON + path.extname(source).toLowerCase()));
}
