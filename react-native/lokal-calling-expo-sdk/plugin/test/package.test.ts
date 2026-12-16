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

test('the package names Core as a peer, at any version', () => {
  // Naming it gives the app one copy of Core, and is how Core's prebuild check finds this package. The version is left
  // to Core's Gradle plugins, which stop an app whose Core is older than the one Calling's Kotlin is built on, or on
  // another line; an exact npm pin would also refuse the newer Cores of the line, which work.
  assert.equal(pkg.peerDependencies['@lokal-dev/react-native-core'], '*');
});
