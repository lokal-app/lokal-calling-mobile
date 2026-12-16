import assert from 'node:assert/strict';
import test from 'node:test';

import { POD_TESTS, withPodTestsSwitch } from './withPodTests.ts';

test('the Podfile gets the test switch once, before use_expo_modules!, and a Podfile without that line fails', () => {
  const podfile = "target 'RNLokalCalling' do\n  use_expo_modules!\n  config = use_native_modules!\nend\n";
  const switched = withPodTestsSwitch(podfile);
  const indented = POD_TESTS.split('\n').map((it) => `  ${it}`).join('\n');
  assert.equal(switched, `target 'RNLokalCalling' do\n${indented}\n  use_expo_modules!\n  config = use_native_modules!\nend\n`);
  assert.equal(withPodTestsSwitch(switched), switched);
  assert.throws(() => withPodTestsSwitch("target 'x' do\nend\n"), /no use_expo_modules! line/);
  // The switch's own values, written out here so a change to them fails.
  assert.ok(switched.includes("if ENV['LOKAL_POD_TESTS'] == '1'"));
  assert.ok(switched.includes("if ['LokalReactNativeCore'].include?(name)"));
  assert.ok(switched.includes("testspecs: ['Tests']"));
});
