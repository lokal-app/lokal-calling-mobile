import assert from 'node:assert/strict';
import { test } from 'node:test';

import { AndroidConfig } from 'expo/config-plugins';

import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

import { addCallUrl, addNotificationColor, addNotificationStrings, CALL_URL_KEY, copyNotificationIcon } from '../build/android';
import { readCallUrl } from '../build/options';

type AndroidManifest = AndroidConfig.Manifest.AndroidManifest;

/** Expo's generated manifest, with the main activity's launcher filter. */
const manifest = (): AndroidManifest => ({
  manifest: {
    $: { 'xmlns:android': 'http://schemas.android.com/apk/res/android' },
    queries: [],
    application: [
      {
        $: { 'android:name': '.MainApplication' },
        activity: [
          {
            $: { 'android:name': '.MainActivity', 'android:exported': 'true' },
            'intent-filter': [
              {
                action: [{ $: { 'android:name': 'android.intent.action.MAIN' } }],
                category: [{ $: { 'android:name': 'android.intent.category.LAUNCHER' } }],
              },
            ],
          },
        ],
      },
    ],
  },
});

const callUrl = (value: string) => {
  const url = readCallUrl(value);
  assert.ok(url);
  return url;
};

const viewFilters = (result: AndroidManifest) =>
  (AndroidConfig.Manifest.getMainActivityOrThrow(result)['intent-filter'] ?? []).filter((filter) =>
    filter.action?.some((action) => action.$['android:name'] === 'android.intent.action.VIEW'),
  );

test('the call URL goes in the meta-data, and the main activity opens it', () => {
  const result = addCallUrl(manifest(), callUrl('myapp://call'));
  const application = AndroidConfig.Manifest.getMainApplicationOrThrow(result);
  assert.deepEqual(AndroidConfig.Manifest.getMainApplicationMetaDataValue(result, CALL_URL_KEY), 'myapp://call');
  assert.ok(application['meta-data']);
  assert.deepEqual(viewFilters(result), [
    {
      action: [{ $: { 'android:name': 'android.intent.action.VIEW' } }],
      category: [{ $: { 'android:name': 'android.intent.category.DEFAULT' } }],
      data: [{ $: { 'android:scheme': 'myapp', 'android:host': 'call' } }],
    },
  ]);
  // The launcher filter stays.
  assert.equal(AndroidConfig.Manifest.getMainActivityOrThrow(result)['intent-filter']?.length, 2);
});

// The filter's details and re-prebuilds are Core's setDeepLink's tests.

test('a manifest without the main activity fails', () => {
  const empty: AndroidManifest = { manifest: { $: { 'xmlns:android': '' }, queries: [], application: [{ $: { 'android:name': '.App' } }] } };
  assert.throws(() => addCallUrl(empty, callUrl('myapp://call')), /MainActivity/);
});

test('notification texts and color go into the app resources, replacing earlier values', () => {
  const strings = addNotificationStrings({ resources: { string: [{ $: { name: 'lokal_calling_incoming_answer' }, _: 'Old' }] } },
    { lokal_calling_incoming_answer: 'Join', lokal_calling_notification_title: 'Acme call' });
  assert.deepEqual(strings.resources.string?.map((item) => [item.$.name, item._]),
    [['lokal_calling_incoming_answer', 'Join'], ['lokal_calling_notification_title', 'Acme call']]);
  const colors = addNotificationColor({ resources: {} }, '#1E88E5');
  assert.deepEqual(colors.resources.color?.map((item) => [item.$.name, item._]), [['lokal_calling_notification_color', '#1E88E5']]);
  assert.deepEqual(addNotificationColor({ resources: {} }), { resources: {} });
});

test('notification texts and color app.json no longer sets are removed, and other entries stay', () => {
  const strings = addNotificationStrings({ resources: { string: [{ $: { name: 'app_name' }, _: 'Acme' }] } },
    { lokal_calling_incoming_title: 'Acme call', lokal_calling_channel_name: 'Calls' });
  // A later prebuild without the incoming title: only that one goes.
  addNotificationStrings(strings, { lokal_calling_channel_name: 'Calls' });
  assert.deepEqual(strings.resources.string?.map((item) => [item.$.name, item._]),
    [['app_name', 'Acme'], ['lokal_calling_channel_name', 'Calls']]);
  addNotificationStrings(strings, {});
  assert.deepEqual(strings.resources.string?.map((item) => item.$.name), ['app_name']);
  const colors = addNotificationColor({ resources: { color: [{ $: { name: 'colorPrimary' }, _: '#000000' }] } }, '#1E88E5');
  addNotificationColor(colors);
  assert.deepEqual(colors.resources.color?.map((item) => item.$.name), ['colorPrimary']);
});

test('the notification icon is copied under the SDK name, replacing a copy of another type', () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'calling-icon-'));
  const drawables = path.join(root, 'android', 'app', 'src', 'main', 'res', 'drawable');
  fs.writeFileSync(path.join(root, 'call.png'), 'png');
  fs.mkdirSync(drawables, { recursive: true });
  fs.writeFileSync(path.join(drawables, 'lokal_calling_ic_call.xml'), 'old');
  copyNotificationIcon(root, path.join(root, 'android'), 'call.png');
  assert.deepEqual(fs.readdirSync(drawables), ['lokal_calling_ic_call.png']);
  // Without an icon, the SDK's own is used again.
  copyNotificationIcon(root, path.join(root, 'android'));
  assert.deepEqual(fs.readdirSync(drawables), []);
  assert.throws(() => copyNotificationIcon(root, path.join(root, 'android'), 'missing.png'), /missing.png doesn't exist/);
});
