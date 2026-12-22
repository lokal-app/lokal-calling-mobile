import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { test } from 'node:test';

import { readSdks } from '@lokal-dev/react-native-core/plugin/build/sdks';
import type { ExpoConfig } from 'expo/config';
import { AndroidConfig, compileModsAsync, type ExportedConfig } from 'expo/config-plugins';

import { CALLING_GRADLE_PLUGIN, CALLING_SDK_VERSION, pkg } from '../build/options';
import withLokalCalling = require('../build/withLokalCalling');
import { CALL_URL_KEY } from '../build/android';

const AGORA = { providers: ['agora'] };

/** An app config after Core's plugin ran. */
const withCore = (): ExpoConfig => ({
  name: 'Demo',
  slug: 'demo',
  _internal: { pluginHistory: { '@lokal-dev/react-native-core': { name: '@lokal-dev/react-native-core', version: '0.1.0' } } },
});

test('Calling joins the Kotlin project with its Gradle plugin and providers', () => {
  const config = withLokalCalling(withCore(), AGORA);
  assert.deepEqual(readSdks(config), [
    {
      name: pkg.name,
      gradlePlugin: { id: CALLING_GRADLE_PLUGIN, version: CALLING_SDK_VERSION },
      properties: { lokalCallingProviders: 'agora' },
    },
  ]);
});

test('an app with two providers names both to the Kotlin project', () => {
  const config = withLokalCalling(withCore(), { providers: ['agora', 'stream'] });
  assert.deepEqual(readSdks(config).map((sdk) => sdk.properties), [{ lokalCallingProviders: 'agora,stream' }]);
});

test("providers are required, as in Calling's Gradle DSL", () => {
  assert.throws(() => withLokalCalling(withCore()), /providers must be a list of provider codes/);
});

test('without callUrl, the plugin still registers manifest cleanup; minSdk stays as the app has it', () => {
  const mods = (withLokalCalling(withCore(), AGORA) as ExportedConfig).mods?.android ?? {};
  assert.equal(typeof mods.manifest, 'function');
  assert.equal(mods.gradleProperties, undefined);
});

test('successive non-clean manifest mods support unset, add, repeat, replace and removal', async () => {
  let manifest: AndroidConfig.Manifest.AndroidManifest = {
    manifest: { $: { 'xmlns:android': 'http://schemas.android.com/apk/res/android' }, queries: [], application: [{
      $: { 'android:name': '.MainApplication' },
      'meta-data': [{ $: { 'android:name': 'consumer.setting', 'android:value': 'keep' } }],
      activity: [{ $: { 'android:name': '.MainActivity' }, 'intent-filter': [{
        action: [{ $: { 'android:name': 'android.intent.action.MAIN' } }],
        category: [{ $: { 'android:name': 'android.intent.category.LAUNCHER' } }],
      }] }],
    }] },
  };
  for (const callUrl of [undefined, 'myapp://call', 'myapp://call', 'otherapp://open/call', undefined]) {
    const config = withLokalCalling(withCore(), { ...AGORA, callUrl }) as ExportedConfig;
    const mod = config.mods?.android?.manifest;
    assert.ok(mod, 'cleanup must also run when callUrl is omitted');
    const result = await mod({ ...config, modRawConfig: config, modResults: manifest, modRequest: {
      projectRoot: '/unused', platformProjectRoot: '/unused/android', platform: 'android', modName: 'manifest', introspect: false,
    } });
    manifest = result.modResults;
    const application = AndroidConfig.Manifest.getMainApplicationOrThrow(manifest);
    const metadata = application['meta-data']!.filter((entry) => entry.$['android:name'] === CALL_URL_KEY);
    assert.deepEqual(metadata.map((entry) => entry.$['android:value']), callUrl ? [callUrl] : []);
    assert.equal(AndroidConfig.Manifest.getMainActivityOrThrow(manifest)['intent-filter']?.length, callUrl ? 2 : 1);
    assert.deepEqual(application['meta-data']![0], { $: { 'android:name': 'consumer.setting', 'android:value': 'keep' } });
  }
});

test('with callUrl, the plugin edits the Android manifest', () => {
  const mods = (withLokalCalling(withCore(), { ...AGORA, callUrl: 'myapp://call' }) as ExportedConfig).mods?.android ?? {};
  assert.equal(typeof mods.manifest, 'function');
});

test('non-clean Expo manifest compilation replaces and removes the URL after XML serialization', async (t) => {
  const projectRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'lokal-calling-prebuild-'));
  t.after(() => fs.rmSync(projectRoot, { recursive: true, force: true }));
  const file = path.join(projectRoot, 'android/app/src/main/AndroidManifest.xml');
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, '<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application android:name=".MainApplication"><activity android:name=".MainActivity"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity></application></manifest>');
  for (const callUrl of ['myapp://call/a&b', 'myapp://other', undefined]) {
    const config = withLokalCalling(withCore(), { ...AGORA, callUrl });
    await compileModsAsync(config, { projectRoot, platforms: ['android'] });
    const manifest = await AndroidConfig.Manifest.readAndroidManifestAsync(file);
    assert.equal(AndroidConfig.Manifest.getMainApplicationMetaDataValue(manifest, CALL_URL_KEY), callUrl ?? null);
    const filters = AndroidConfig.Manifest.getMainActivityOrThrow(manifest)['intent-filter']!;
    assert.equal(filters.length, callUrl ? 2 : 1);
    if (callUrl?.includes('&')) assert.match(fs.readFileSync(file, 'utf8'), /a&amp;b/);
  }
});

test('Core must come first', () => {
  assert.throws(() => withLokalCalling({ name: 'Demo', slug: 'demo' }, AGORA), /add "@lokal-dev\/react-native-core" before/);
});

test('bad options fail before anything changes', () => {
  assert.throws(() => withLokalCalling(withCore(), { providers: [''] }), /providers\[0\] must be a provider code/);
  assert.throws(() => withLokalCalling(withCore(), { ...AGORA, callUrl: 'myapp:call' }), /callUrl must be a lowercase deep link/);
});

test('the plugin runs once', () => {
  const config = withLokalCalling(withLokalCalling(withCore(), AGORA), AGORA);
  assert.equal(readSdks(config).length, 1);
});
