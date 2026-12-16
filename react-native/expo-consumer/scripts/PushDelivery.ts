// The demo's logged call pushes, delivered to test phones without FCM or APNs, as the CMP demo's
// tools/simulate_push.py does: adb for an Android phone, `xcrun simctl push` for an iOS simulator.

import { spawnSync } from 'node:child_process';

const APP_ID = 'com.lokalapps.sdk.calling.reactnative.expo';
// The test app's stand-in for an FCM service: modules/simulated-push.
const RECEIVER = `${APP_ID}/${APP_ID}.push.SimulatedPushReceiver`;
// The SDK reads one entry, under this key, with the push as a JSON string.
export const DATA_KEY = 'lokal_calling';
// Foreground priority, as FCM gives a high-priority message.
const FLAG_RECEIVER_FOREGROUND = '0x10000000';
// A high-priority FCM message puts the app on Android's temporary allowlist for about 10 s, so it can reach Agora
// while the phone dozes.
const ALLOWLIST_MILLIS = '10000';
// The receiver's flag for the JS path: it starts a headless JS task with the push, as a push library does.
const JS_EXTRA = 'simulated_push_js';

export type Phone = { kind: 'android'; serial: string } | { kind: 'simulator'; udid: string };

/** `--phone 1001=emulator-5556 --phone 1002=sim:<udid>`: which phone each user is on. */
export function readPhones(args: string[]): Map<string, Phone> {
  const phones = new Map<string, Phone>();
  args.forEach((arg, index) => {
    if (arg !== '--phone') return;
    const [user, target] = (args[index + 1] ?? '').split('=');
    if (!user || !target) throw new Error('--phone needs <user>=<adb serial or sim:udid>.');
    phones.set(user, target.startsWith('sim:') ? { kind: 'simulator', udid: target.slice(4) } : { kind: 'android', serial: target });
  });
  return phones;
}

export function describePhone(phone: Phone): string {
  return phone.kind === 'android' ? phone.serial : `sim:${phone.udid}`;
}

/** Sends the push's data to the phone, and gives what the delivery command printed. [js]: Android hands it to JS. */
export function deliver(phone: Phone, push: object, title: string, js = false): string {
  const json = JSON.stringify(push);
  if (phone.kind === 'android') {
    run('adb', ['-s', phone.serial, 'shell', 'cmd', 'deviceidle', 'tempwhitelist', '-d', ALLOWLIST_MILLIS, APP_ID]);
    // adb joins the arguments for the phone's shell, so the JSON is quoted for it.
    return run('adb', ['-s', phone.serial, 'shell', 'am', 'broadcast', '-f', FLAG_RECEIVER_FOREGROUND, '-n', RECEIVER,
      ...(js ? ['--ez', JS_EXTRA, 'true'] : []), '--es', DATA_KEY, `'${json.replaceAll("'", `'\\''`)}'`]);
  }
  // A simulator takes no VoIP pushes, so this is a regular notification with the same data entry.
  const payload = { aps: { alert: { title, body: 'Lokal call push' } }, [DATA_KEY]: json };
  return run('xcrun', ['simctl', 'push', phone.udid, APP_ID, '-'], JSON.stringify(payload));
}

function run(command: string, args: string[], input?: string): string {
  const result = spawnSync(command, args, { input, encoding: 'utf8', timeout: 20_000 });
  return `${result.stdout ?? ''}${result.stderr ?? ''}${result.error ? String(result.error) : ''}`.trim();
}
