import assert from 'node:assert/strict';
import test from 'node:test';

import { defaultSettings } from '../data/DemoSettings.ts';
import { DemoBackendService } from './DemoBackendService.ts';

function backend() {
  return new DemoBackendService({ appId: 'test-app', token: (user, channel, lifetime) => `${user}:${channel}:${lifetime}`,
    wait: async () => {}, callId: () => 'rn-test-call' });
}

test('strict backend requires a created user and supports failure and retry', async () => {
  const service = backend();
  const setup = { ...defaultSettings('1001'), partnerId: '1002', backendMode: 'agora-strict' as const };
  assert.equal(await service.userReady(setup), false);
  await assert.rejects(service.connect(setup), /Create/);
  await assert.rejects(service.createUser({ ...setup, failUsers: true }), /refused/);
  await service.createUser(setup);
  assert.equal(await service.userReady(setup), true);
  assert.equal((await service.connect(setup)).providers[0].provider_data.user_id, 1001);
  assert.equal((await service.connect(setup)).settings.call_step_mode, 'parallel');
  assert.equal((await service.connect({ ...setup, stepMode: 'sequential' })).settings.call_step_mode, 'sequential');
  await assert.rejects(service.connect({ ...setup, failTokens: true }), /token/);
  await assert.rejects(service.call({ ...setup, failRooms: true }), /room/);
  assert.equal((await service.call(setup)).provider_data.channel_name, 'rn-test-call');
});

test('credentials use the requested media channel and reject a different user', async () => {
  const service = backend();
  const setup = defaultSettings('1001');
  const request = { provider: 'agora', data: { user_id: 1001, tokens: [{ scope: 'media', channel_name: 'a-call' }] } };
  assert.deepEqual(await service.credentials(setup, request), { rtm_token: '1001:a-call:3600', rtc_token: '1001:a-call:3600' });
  const both = { provider: 'agora', data: { user_id: 1001, tokens: [{ scope: 'signaling' }, { scope: 'media', channel_name: 'a-call' }] } };
  assert.deepEqual(await service.credentials(setup, both), { rtm_token: '1001:a-call:3600', rtc_token: '1001:a-call:3600' });
  await assert.rejects(service.credentials(setup, { provider: 'agora', data: { user_id: 1001, tokens: [] } }), /list of tokens/);
  await assert.rejects(service.credentials(setup, { ...request, data: { ...request.data, user_id: 1002 } }), /connected user/);
});

for (const mode of ['agora', 'agora-strict'] as const) {
  test(`${mode} isolates repeated and parallel calls and issues both peers tokens for the invitation's room`, async () => {
    let sequence = 0;
    const service = new DemoBackendService({ appId: 'test-app', wait: async () => {},
      callId: () => `rn-room-${++sequence}`, token: (user, channel) => `${user}:${channel}` });
    const caller = { ...defaultSettings('1081'), partnerId: '1082', backendMode: mode };
    const callee = { ...defaultSettings('1082'), partnerId: '1081', backendMode: mode };
    await service.createUser(caller);
    await service.createUser(callee);
    const first = await service.call(caller);
    const again = await service.call(caller);
    const parallel = await service.call({ ...caller, userId: '1082', partnerId: '1083' });
    assert.equal(first.provider_data.channel_name, first.call_id);
    assert.equal(new Set([first, again, parallel].map(call => call.provider_data.channel_name)).size, 3);
    for (const peer of [caller, callee]) {
      const answer = await service.credentials(peer, { provider: 'agora', data: {
        user_id: Number(peer.userId), tokens: [{ scope: 'media', channel_name: first.provider_data.channel_name }],
      } });
      assert.equal(answer.rtc_token, `${peer.userId}:${first.provider_data.channel_name}`);
    }
  });
}

test('manual calls use the entered channel, or the call ID when it is empty', async () => {
  const service = backend();
  const setup = { ...defaultSettings('1001'), partnerId: '1002', manualCredentials: true, rtcToken: 'manual-audio', channel: 'my-room' };
  const call = await service.call(setup);
  assert.deepEqual(call.provider_data, { peer_id: 1002, channel_name: 'my-room', rtc_token: 'manual-audio' });
  assert.equal(call.call_id, 'rn-test-call');
  assert.equal((await service.call({ ...setup, channel: '' })).provider_data.channel_name, 'rn-test-call');
  assert.equal((await service.call({ ...setup, manualCredentials: false })).provider_data.channel_name, 'rn-test-call');
});

test('a user ID goes as a number only when the number is the same ID', async () => {
  const { agoraUserId } = await import('../providers/agora/TokenRequests.ts');
  assert.equal(agoraUserId('1001'), 1001);
  // 001001 as the number 1001 is another user than the one the token is for.
  assert.equal(agoraUserId('001001'), '001001');
  assert.equal(agoraUserId('12345678901234567890'), '12345678901234567890');
  assert.equal(agoraUserId('alice'), 'alice');
});

test('a strict user restored as connected after a restart is still ready', async () => {
  const service = backend();
  const setup = { ...defaultSettings('1001'), partnerId: '1002', backendMode: 'agora-strict' as const };
  service.restoreUser(setup);
  assert.equal(await service.userReady(setup), true);
  assert.equal((await service.connect(setup)).providers[0].provider_data.user_id, 1001);
  // Only strict mode creates users, and only this user was connected.
  assert.equal(await service.userReady({ ...setup, userId: '1002' }), false);
});
