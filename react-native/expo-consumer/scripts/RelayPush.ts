// Optional test transport only. Normal calls and token renewal do not need this process.
import { spawn } from 'node:child_process';
import { createInterface } from 'node:readline';
import { deliver, describePhone, readPhones } from './PushDelivery.ts';
import { readRelayMessage } from './RelayMessage.ts';

const phones = readPhones(process.argv.slice(2));
const js = process.argv.includes('--js-push');
if (phones.size < 2) throw new Error('Use --phone 1001=<adb serial> --phone 1002=<adb serial or sim:udid>.');
const targets = [...phones.values()].map(describePhone);
if (new Set(targets).size !== targets.length) throw new Error('Each test user needs a different device.');

const watchers = [...phones.entries()].flatMap(([user, phone]) => {
  if (phone.kind !== 'android') return [];
  const watcher = spawn('adb', ['-s', phone.serial, 'logcat', '-v', 'raw', '-T', '1', 'ReactNativeJS:I', '*:S'],
    { stdio: ['ignore', 'pipe', 'inherit'] });
  console.log(`Watching ${user} on ${phone.serial}. Pushes follow each call's peer ID.`);
  createInterface({ input: watcher.stdout }).on('line', (line) => {
    const message = readRelayMessage(line);
    if (!message) return;
    const target = phones.get(message.to);
    if (!target || describePhone(target) === describePhone(phone)) {
      console.log(`Skipped ${message.push.call_id}: no other device for user ${message.to}.`);
      return;
    }
    console.log(`${phone.serial} -> ${describePhone(target)}: ${message.push.action} ${message.push.call_id}`);
    console.log(deliver(target, message.push, String(message.push.title ?? 'Incoming call'), js));
  });
  watcher.once('error', (error) => { console.error(String(error)); process.exitCode = 1; });
  return [watcher];
});
if (watchers.length === 0) throw new Error('The relay needs at least one Android source; simulator logs are not watched.');
process.on('SIGINT', () => { watchers.forEach((watcher) => watcher.kill()); });
process.on('SIGTERM', () => { watchers.forEach((watcher) => watcher.kill()); });
