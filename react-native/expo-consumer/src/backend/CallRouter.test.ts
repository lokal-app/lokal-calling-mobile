import assert from 'node:assert/strict';
import test from 'node:test';
import type { CallStatus } from '@lokal-dev/react-native-calling';
import { CallRouter, routingLabel } from './CallRouter.ts';

const failed = (code: string): CallStatus => ({ type: 'failed', error: { code, message: 'Made up.', providerCode: null } } as CallStatus);

test('a call goes to the one provider, or to the split\'s share', () => {
  const rolls = [29, 30];
  const router = new CallRouter(() => rolls.shift() ?? 0);
  assert.equal(router.route(), 'agora');
  router.routing = { type: 'only', provider: 'stream' };
  assert.equal(router.route(), 'stream');
  router.routing = { type: 'split', agoraPercent: 30 };
  assert.equal(router.route(), 'agora');
  assert.equal(router.route(), 'stream');
  assert.equal(routingLabel(router.routing), 'split: 30% agora, 70% stream');
});

test('a call that fails on its provider before it connects gets one backup on the other', () => {
  const router = new CallRouter();
  router.made('first', 'agora');
  // Off until the switch is on.
  assert.equal(router.backupFor({ callId: 'first', connected: false, status: failed('PROVIDER_FAILURE') }), null);
  router.backup = true;
  assert.equal(router.backupFor({ callId: 'first', connected: false, status: failed('PROVIDER_FAILURE') }), 'stream');
  assert.equal(router.backupFor({ callId: 'first', connected: false, status: { type: 'ended', reason: 'UNREACHABLE' } }), 'stream');
  // A backup call gets no backup of its own.
  router.made('second', 'stream', true);
  assert.equal(router.backupFor({ callId: 'second', connected: false, status: failed('PROVIDER_FAILURE') }), null);
});

test('no backup for a call that connected, that a person ended, that the phone failed, or that the backend never made', () => {
  const router = new CallRouter();
  router.backup = true;
  router.made('mine', 'stream');
  assert.equal(router.backupFor({ callId: 'mine', connected: true, status: failed('CONNECTION_LOST') }), null);
  assert.equal(router.backupFor({ callId: 'mine', connected: false, status: { type: 'ended', reason: 'DECLINED' } }), null);
  assert.equal(router.backupFor({ callId: 'mine', connected: false, status: failed('PERMISSION_REQUIRED') }), null);
  assert.equal(router.backupFor({ callId: 'incoming', connected: false, status: failed('PROVIDER_FAILURE') }), null);
  assert.equal(router.backupFor({ callId: 'mine', connected: false, status: failed('TIMEOUT') }), 'agora');
});
