import assert from 'node:assert/strict';
import { test } from 'node:test';

import { CALLING_SDK_VERSION, readCallUrl, readNotification, readProviders, requireCallingSdkVersion } from '../build/options';

test('the native version comes from package.json, trimmed', () => {
  assert.equal(requireCallingSdkVersion({ name: 'p', version: ' 0.22.0 ' }), '0.22.0');
  assert.match(CALLING_SDK_VERSION, /^\d+\.\d+\.\d+(-[0-9A-Za-z.-]+)?$/);
});

test('a missing or blank version fails', () => {
  const fails = (packageJson: Parameters<typeof requireCallingSdkVersion>[0]) =>
    assert.throws(() => requireCallingSdkVersion(packageJson), /must declare a version/);
  fails(undefined);
  fails({ name: 'p' });
  fails({ name: 'p', version: '  ' });
  fails({ name: 'p', version: 22 });
});

test('provider codes are trimmed and joined with commas; the Kotlin file checks them', () => {
  assert.equal(readProviders([' agora ', 'Zoom']), 'agora,Zoom');
  assert.equal(readProviders(['agora', 'stream']), 'agora,stream');
});

test('bad providers fail with the reason', () => {
  assert.throws(() => readProviders(undefined), /must be a list of provider codes/);
  assert.throws(() => readProviders([]), /must be a list of provider codes/);
  assert.throws(() => readProviders('agora'), /must be a list of provider codes/);
  assert.throws(() => readProviders(['agora', 'a,b']), /providers\[1\] must be a provider code/);
  assert.throws(() => readProviders([7]), /providers\[0\] must be a provider code/);
});

test('the call URL is optional, and split for the manifest', () => {
  assert.equal(readCallUrl(undefined), undefined);
  assert.deepEqual(readCallUrl('myapp://call'), { value: 'myapp://call', scheme: 'myapp', host: 'call' });
  assert.deepEqual(readCallUrl('my-app.v2://call/'), { value: 'my-app.v2://call/', scheme: 'my-app.v2', host: 'call' });
  assert.deepEqual(readCallUrl('myapp://open/call'), { value: 'myapp://open/call', scheme: 'myapp', host: 'open', path: '/call' });
});

test("a call URL Android can't match, or with a query, fails", () => {
  for (const bad of ['', 'myapp', 'myapp:call', 'MyApp://call', 'myapp://Call', 'myapp://call?x=1', 'myapp://call#x', ' myapp://call', 7]) {
    assert.throws(() => readCallUrl(bad), /callUrl must be a lowercase deep link/, String(bad));
  }
});

test('notification styling becomes the SDK resources it replaces', () => {
  assert.equal(readNotification(undefined), undefined);
  assert.deepEqual(readNotification({
    color: '#1E88E5',
    icon: './assets/call.png',
    ongoing: { title: 'Acme call', channelName: 'Calls' },
    incoming: { title: 'Acme call', unknownCaller: "Someone's calling" },
  }), {
    color: '#1E88E5',
    icon: './assets/call.png',
    strings: {
      lokal_calling_notification_title: 'Acme call',
      lokal_calling_channel_name: 'Calls',
      lokal_calling_incoming_title: 'Acme call',
      lokal_calling_incoming_unknown_caller: "Someone's calling",
    },
  });
});

test('bad notification styling fails with the reason', () => {
  assert.throws(() => readNotification('blue'), /notification must be an object/);
  assert.throws(() => readNotification({ colour: '#000000' }), /unknown keys: colour/);
  assert.throws(() => readNotification({ color: 'blue' }), /color must be a color/);
  assert.throws(() => readNotification({ icon: './call.jpg' }), /icon must be a file path ending in/);
  assert.throws(() => readNotification({ ongoing: { titel: 'x' } }), /ongoing has unknown keys: titel/);
  assert.throws(() => readNotification({ incoming: { title: ' ' } }), /incoming.title must be a text/);
  // Android's call style shows its own Answer, Decline and Hang up.
  assert.throws(() => readNotification({ incoming: { answer: 'Join' } }), /incoming has unknown keys: answer/);
});
