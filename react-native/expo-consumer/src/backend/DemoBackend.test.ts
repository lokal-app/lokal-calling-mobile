import assert from 'node:assert/strict';
import test from 'node:test';
import { defaultSettings } from '../data/DemoSettings.ts';
import { DemoTimeline } from '../timeline/DemoTimeline.ts';
import { DemoBackend } from './DemoBackend.ts';
import { issueToken } from '../providers/agora/LocalTokenSource.ts';

test('the demo prepares and renews credentials locally with HTTP unavailable', async () => {
  const original = globalThis.fetch;
  globalThis.fetch = (() => { throw new Error('Unexpected HTTP request'); }) as typeof fetch;
  try {
    const timeline = new DemoTimeline();
    const backend = new DemoBackend(timeline, { appId: 'a'.repeat(32), wait: async () => {},
      token: (userId, channel, lifetimeSeconds) => issueToken({ appId: 'a'.repeat(32), certificate: 'b'.repeat(32), userId, channel, lifetimeSeconds }).token });
    const setup = { ...defaultSettings('1001'), partnerId: '1002' };
    assert.equal((await backend.userReady(setup)).ready, true);
    const connect = await backend.connect(setup);
    assert.ok(Array.isArray(connect.providers));
    const call = await backend.call(setup);
    assert.match(String(call.call_id), /^rn-/);
    assert.notEqual((await backend.call(setup)).call_id, call.call_id);
    const request = { provider: 'agora', data: { user_id: 1001, tokens: [{ scope: 'media', channel_name: 'incoming-room', call_id: 'incoming-call' }] } };
    const answer = await backend.credentials(setup, request);
    assert.match(String(answer.rtc_token), /^007/);
    assert.equal(timeline.getSnapshot().at(-1)?.callId, 'incoming-call');
    await assert.rejects(backend.credentials(setup, { ...request, data: { ...request.data, user_id: 'another-user' } }));
    assert.equal(timeline.getSnapshot().at(-1)?.callId, 'incoming-call');
    assert.ok(timeline.getSnapshot().every((entry) => entry.kind === 'backend' && !entry.summary.includes('HTTP')));
  } finally { globalThis.fetch = original; }
});
