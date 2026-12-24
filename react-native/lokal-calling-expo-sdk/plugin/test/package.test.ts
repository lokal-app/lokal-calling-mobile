import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { test } from 'node:test';

// Compiled to plugin/test-build, two levels under the package.
const packageRoot = path.resolve(__dirname, '..', '..');
const pkg = JSON.parse(fs.readFileSync(path.join(packageRoot, 'package.json'), 'utf8'));
const sdkFile = (file: string) => fs.readFileSync(path.join(packageRoot, '../../kmp/sdk', file), 'utf8');

test('the package and the Kotlin SDK are at one version', () => {
  const gradleVersion = /^sdkVersion=(.+)$/m.exec(sdkFile('gradle.properties'))?.[1];
  assert.equal(gradleVersion, pkg.version);
});

test('the package ships no Maven files, and packing runs no Gradle', () => {
  // Apps take the Kotlin SDK from Lokal's Maven repository by version, which Core's config plugin adds.
  assert.ok(!pkg.files.includes('maven'));
  // A folder an older pack left here would still be used: Core adds a package's maven/ folder to the app's build.
  assert.ok(!fs.existsSync(path.join(packageRoot, 'maven')), 'Delete lokal-calling-expo-sdk/maven: an older npm pack left it.');
  for (const script of ['prepare', 'prepack']) assert.doesNotMatch(pkg.scripts[script], /gradle/i);
  assert.equal(pkg.publishConfig.registry, 'https://registry.npmjs.org/');
  assert.equal(pkg.publishConfig.access, 'public');
});

test('the package supports the Expo SDKs Core does', () => {
  const core = JSON.parse(fs.readFileSync(require.resolve('@lokal-dev/react-native-core/package.json'), 'utf8'));
  assert.equal(pkg.peerDependencies.expo, core.peerDependencies.expo);
});

test("the pod takes its iOS minimum from Core's package.json", () => {
  const podspec = fs.readFileSync(path.join(packageRoot, 'ios', 'LokalReactNativeCalling.podspec'), 'utf8');
  assert.match(podspec, /s\.platforms = \{ :ios => core\['lokalCoreSdk'\]\['iosMinimum'\] \}/);
  assert.doesNotMatch(podspec, /:ios => '\d/);
});

test('every pin of Core is the version the Kotlin SDK builds on', () => {
  // The catalog says which Core Calling is built on. The others say which Core is installed beside it: in the test
  // app, in the lock file CI installs from, and in the Compose demo. One left behind would test Calling beside a
  // Core it isn't built on, or build the config plugin against another Core's.
  const repoRoot = path.join(packageRoot, '../..');
  const read = (file: string) => fs.readFileSync(path.join(repoRoot, file), 'utf8');
  const core = /^lokal-core-sdk = "(.+)"$/m.exec(sdkFile('gradle/libs.versions.toml'))?.[1];
  assert.ok(core, "kmp/sdk/gradle/libs.versions.toml doesn't name lokal-core-sdk.");
  const name = '@lokal-dev/react-native-core';
  const pins: Record<string, string | undefined> = {
    'react-native/expo-consumer/package.json': JSON.parse(read('react-native/expo-consumer/package.json')).dependencies[name],
    'react-native/package-lock.json': JSON.parse(read('react-native/package-lock.json')).packages[`node_modules/${name}`]?.version,
    'kmp/compose-consumer/settings.gradle.kts': /id\("com\.lokalapps\.sdk\.core\.settings"\) version "(.+)"/.exec(read('kmp/compose-consumer/settings.gradle.kts'))?.[1],
    'kmp/compose-consumer/gradle/libs.versions.toml': /^lokal-core-sdk = "(.+)"$/m.exec(read('kmp/compose-consumer/gradle/libs.versions.toml'))?.[1],
  };
  for (const [file, pin] of Object.entries(pins)) assert.equal(pin, core, `${file} is on Core ${pin}, and Calling builds on ${core}.`);
});

test('the package names Core as a peer, at any version', () => {
  // Naming it gives the app one copy of Core, and is how Core's prebuild check finds this package. The version is left
  // to Core's Gradle plugins, which stop an app whose Core is older than the one Calling's Kotlin is built on, or on
  // another line; an exact npm pin would also refuse the newer Cores of the line, which work.
  assert.equal(pkg.peerDependencies['@lokal-dev/react-native-core'], '*');
});
