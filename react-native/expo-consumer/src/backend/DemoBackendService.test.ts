import assert from 'node:assert/strict';
import test from 'node:test';

import { defaultSettings } from '../data/DemoSettings.ts';
import { DemoBackendService } from './DemoBackendService.ts';

function backend() {
  return new DemoBackendService({ appId: 'test-app', token: (user, channel, lifetime) => `${user}:${channel}:${lifetime}`,
    callId: () => 'rn-test-call' });
}

test('Agora connect data carries a number user ID, a fresh token and the chosen step mode', async () => {
  const service = backend();
  const setup = { ...defaultSettings('1001'), partnerId: '1002' };
  const connect = await service.connect(setup);
  assert.deepEqual(connect.providers, [{ provider: 'agora', provider_data: { app_id: 'test-app', user_id: 1001, rtm_token: '1001:rn-audio-demo:3600' } }]);
  assert.equal(connect.settings.call_step_mode, 'parallel');
  assert.equal(connect.settings.android_telecom_enabled, true);
  assert.equal((await service.connect({ ...setup, stepMode: 'sequential' })).settings.call_step_mode, 'sequential');
  // With the channel the screen starts with, a call's room is its own call ID, so two calls at once don't share one.
  const made = await service.call(setup);
  assert.equal(made.provider_data.channel_name, made.call_id);
  // A typed channel is the call's room. So is the one on screen when the tokens were entered by hand for it.
  assert.equal((await service.call({ ...setup, channel: 'my-room' })).provider_data.channel_name, 'my-room');
  assert.equal((await service.call({ ...setup, manualCredentials: true })).provider_data.channel_name, 'rn-audio-demo');
  assert.deepEqual((await service.connect({ ...setup, channel: 'my-room' })).providers[0].provider_data.rtm_token, '1001:my-room:3600');
  await assert.rejects(service.call({ ...setup, partnerId: '1001' }), /another test user/);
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

test("with no channel set, repeated and parallel calls get their own rooms, and both peers get tokens for the invitation's room", async () => {
  let sequence = 0;
  const service = new DemoBackendService({ appId: 'test-app', callId: () => `rn-room-${++sequence}`, token: (user, channel) => `${user}:${channel}` });
  const caller = { ...defaultSettings('1081'), partnerId: '1082', channel: '' };
  const callee = { ...defaultSettings('1082'), partnerId: '1081', channel: '' };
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

test('calls use the entered channel, manual or not, or the call ID when it is empty', async () => {
  const service = backend();
  const setup = { ...defaultSettings('1001'), partnerId: '1002', manualCredentials: true, rtcToken: 'manual-audio', channel: 'my-room' };
  const call = await service.call(setup);
  assert.deepEqual(call.provider_data, { peer_id: 1002, channel_name: 'my-room', rtc_token: 'manual-audio' });
  assert.equal(call.call_id, 'rn-test-call');
  assert.equal((await service.call({ ...setup, channel: '' })).provider_data.channel_name, 'rn-test-call');
  assert.deepEqual((await service.call({ ...setup, manualCredentials: false })).provider_data, { peer_id: 1002, channel_name: 'my-room' });
});

test('a user ID goes as a number only when the number is the same ID', async () => {
  const { agoraUserId } = await import('../providers/agora/TokenRequests.ts');
  assert.equal(agoraUserId('1001'), 1001);
  // 001001 as the number 1001 is another user than the one the token is for.
  assert.equal(agoraUserId('001001'), '001001');
  assert.equal(agoraUserId('12345678901234567890'), '12345678901234567890');
  assert.equal(agoraUserId('alice'), 'alice');
});

function streamBackend() {
  return new DemoBackendService({ appId: 'test-app', token: () => 'agora-token', callId: () => 'rn-test-call',
    stream: { apiKey: 'made-up-api-key', token: (user, lifetime) => `${user}:${lifetime}` } });
}

test('Stream connect data, call data and token answers use text user IDs and one user token', async () => {
  const service = streamBackend();
  const setup = { ...defaultSettings('1001'), partnerId: '1002', backendMode: 'stream' as const, lifetime: 300 };
  const connect = await service.connect(setup);
  assert.deepEqual(connect.providers, [{ provider: 'stream', provider_data: {
    api_key: 'made-up-api-key', user_id: '1001', user_token: '1001:300', server_id: 'lokal-demo-server' } }]);
  const call = await service.call(setup);
  assert.equal(call.provider, 'stream');
  assert.equal(call.call_id, 'rn-test-call');
  assert.deepEqual(call.provider_data, { peer_id: '1002', stream_call_type: 'default' });
  assert.deepEqual(await service.credentials(setup, { provider: 'stream', data: { user_id: '1001' } }), { user_token: '1001:300' });
});

test('a Stream token request for another user, another provider or a number ID is refused', async () => {
  const service = streamBackend();
  const setup = { ...defaultSettings('1001'), backendMode: 'stream' as const };
  await assert.rejects(service.credentials(setup, { provider: 'stream', data: { user_id: '1002' } }), /connected user/);
  await assert.rejects(service.credentials(setup, { provider: 'stream', data: { user_id: 1001 } }), /connected user/);
  await assert.rejects(service.credentials(setup, { provider: 'agora', data: { user_id: '1001' } }), /not for Stream/);
  await assert.rejects(service.credentials({ ...setup, backendMode: 'agora' }, { provider: 'stream', data: { user_id: 1001 } }), /not for Agora/);
});

test('a backend without Stream keys says so', async () => {
  const setup = { ...defaultSettings('1001'), partnerId: '1002', backendMode: 'stream' as const };
  await assert.rejects(backend().connect(setup), /no Stream API key/);
});

test("the Stream backend ends a call with a custom event from its own user", async () => {
  const sent: { url: string; headers: Record<string, string>; body: unknown }[] = [];
  const service = new DemoBackendService({ appId: 'test-app', token: () => 'agora-token',
    stream: { apiKey: 'made-up-api-key', token: () => 'user-token', serverToken: () => 'made-up-server-token' },
    post: async (url, headers, body) => { sent.push({ url, headers, body: JSON.parse(body) }); return { status: 201, body: '{}' }; } });
  const event = await service.endCall('stream', 'rn-test-call', { peer_id: '1002', stream_call_type: 'audio_room' });
  assert.deepEqual(sent.map((it) => it.url), [
    'https://video.stream-io-api.com/api/v2/users?api_key=made-up-api-key',
    'https://video.stream-io-api.com/api/v2/video/call/audio_room/rn-test-call/event?api_key=made-up-api-key',
  ]);
  assert.equal(sent[0].headers.Authorization, 'made-up-server-token');
  assert.equal(sent[0].headers['stream-auth-type'], 'jwt');
  assert.deepEqual(sent[0].body, { users: { 'lokal-demo-server': { id: 'lokal-demo-server' } } });
  assert.deepEqual(sent[1].body, { user_id: 'lokal-demo-server', custom: {
    lokal_calling: { call_id: 'rn-test-call', action: 'end' }, app: { type: 'CALL_ENDED', reason: 'demo' } } });
  assert.deepEqual(event, sent[1].body);
});

test("a refusal from Stream fails the end, and Agora's backend can't end a call", async () => {
  const service = new DemoBackendService({ appId: 'test-app', token: () => 'agora-token',
    stream: { apiKey: 'made-up-api-key', token: () => 'user-token', serverToken: () => 'made-up-server-token' },
    post: async () => ({ status: 403, body: 'refused' }) });
  await assert.rejects(service.endCall('stream', 'rn-test-call', {}), /Stream answered 403 to users: refused/);
  await assert.rejects(service.endCall('agora', 'rn-test-call', {}), /Agora backend can't end a call/);
  await assert.rejects(service.endCall('other', 'rn-test-call', {}), /no backend for other/);
});
