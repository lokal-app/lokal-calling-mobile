import assert from 'node:assert/strict';
import test from 'node:test';
import { readRelayMessage } from './RelayMessage.ts';
import { readPhones } from './PushDelivery.ts';

test('the optional relay reads only complete targeted push messages', () => {
  const message = { to: '1002', push: { action: 'ring', call_id: 'test-call', provider_data: { channel: 'unique-room' } } };
  assert.deepEqual(readRelayMessage(`I ReactNativeJS: [RNCallingPush] ${JSON.stringify(message)}`), message);
  assert.equal(readRelayMessage('ordinary SDK log'), null);
  assert.equal(readRelayMessage('[RNCallingPush] {broken'), null);
  assert.equal(readRelayMessage('[RNCallingPush] {"to":"1002","push":{}}'), null);
  assert.equal(readPhones(['--phone', '1001=emulator-5554', '--phone', '1002=sim:test']).get('1002')?.kind, 'simulator');
});
