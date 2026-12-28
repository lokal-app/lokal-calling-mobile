import assert from 'node:assert/strict';
import test from 'node:test';
import type { CallHandle, ConnectResult } from '@lokal-dev/react-native-calling';

import type { DemoSettings } from '../data/DemoSettings.ts';
import { DemoTimeline } from '../timeline/DemoTimeline.ts';
import { CallController } from './CallController.ts';
import { DemoSession } from './DemoSession.ts';
import { InspectorController } from './InspectorController.ts';
import { DemoPushSimulation, type SimulatedPush } from '../push/DemoPushSimulation.ts';
import { isObject } from '../sdk/TestDocuments.ts';

function fixture(connect: () => Promise<ConnectResult>, call: () => Promise<Record<string, unknown>> = async () => ({})) {
  const session = new DemoSession('1001');
  let credentialSetup: DemoSettings | null = null;
  const backend = {
    connect: async () => ({}), call,
    credentials: async (setup: DemoSettings) => { credentialSetup = setup; return { rtc_token: 'fresh' }; },
  };
  const sdk = { connect, disconnect: async () => ({ type: 'accepted' as const }), shutdown: () => {},
    call: () => { throw new Error('Not calling in this test.'); }, handlePush: () => true };
  const controller = new CallController(() => session, backend, new DemoTimeline(), new InspectorController(), sdk);
  return { session, controller, credentialSetup: () => credentialSetup };
}

function pushFixture() {
  const session = new DemoSession('1001');
  const pushes: SimulatedPush[] = [];
  const timeline = new DemoTimeline();
  const simulation = new DemoPushSimulation(timeline, { now: () => 10_000, emit: (push) => { pushes.push(push); } });
  let outcome: ConnectResult = { type: 'applied', providers: { agora: { type: 'online' } }, unknownProviders: [] };
  const controller = new CallController(() => session, {
    connect: async () => ({ settings: { incoming_call_ring_timeout_millis: 30_000 } }),
    credentials: async () => ({}), call: async () => ({ call_id: 'ring-test', provider_data: { peer_id: 1002, channel_name: 'test-room' } }),
  }, timeline, new InspectorController(), {
    connect: async () => {
      await controller.connectData({ callingSdkVersion: 'test', providers: [] });
      return outcome;
    },
    disconnect: async () => ({ type: 'accepted' }), shutdown: () => {}, handlePush: () => true,
    call: () => ({ context: {}, state: () => ({}) }) as unknown as CallHandle,
  }, simulation);
  return { session, controller, pushes, result: (value: ConnectResult) => { outcome = value; } };
}

test('a rejected connect cannot change the applied ring timeout used by pushes', async () => {
  const value = pushFixture();
  value.session.saveDocument('connect', JSON.stringify({ settings: { incoming_call_ring_timeout_millis: 60_000 } }));
  await value.controller.connect();
  value.session.saveDocument('connect', JSON.stringify({ settings: { incoming_call_ring_timeout_millis: 0 } }));
  value.result({ type: 'no_data', error: { code: 'INVALID_CONFIGURATION', message: 'Invalid timeout.', providerCode: null } });
  await value.controller.connect();
  await value.controller.call();
  await value.controller.askForPush('ring', 'ring-test');
  assert.equal(value.pushes[0]?.push.expires_at, 70_000);
});

test('an applied connect without a ring setting returns pushes to the SDK default', async () => {
  const value = pushFixture();
  value.session.saveDocument('connect', JSON.stringify({ settings: { incoming_call_ring_timeout_millis: 60_000 } }));
  await value.controller.connect();
  value.session.saveDocument('connect', '{}');
  await value.controller.connect();
  await value.controller.call();
  await value.controller.askForPush('ring', 'ring-test');
  assert.equal(value.pushes[0]?.push.expires_at, 40_000);
});

test('a call keeps its push timeout when the connection settings change later', async () => {
  const value = pushFixture();
  value.session.saveDocument('connect', JSON.stringify({ settings: { incoming_call_ring_timeout_millis: 60_000 } }));
  await value.controller.connect();
  await value.controller.call();
  value.session.resetDocuments();
  await value.controller.connect();
  await value.controller.askForPush('ring', 'ring-test');
  assert.equal(value.pushes[0]?.push.expires_at, 70_000);
});

test('edited call data keeps the generated room unless a room is explicitly overridden', async () => {
  for (const channel of [undefined, 'manual-token-room']) {
    const value = pushFixture();
    value.session.saveDocument('call', JSON.stringify({ provider_data: { peer_id: 1003, ...(channel ? { channel_name: channel } : {}) } }));
    await value.controller.call();
    await value.controller.askForPush('ring', 'ring-test');
    const providerData = value.pushes[0]?.push.provider_data;
    assert.ok(isObject(providerData));
    assert.equal(providerData.channel_name, channel ?? 'test-room');
    assert.equal(value.pushes[0]?.to, '1003');
  }
});

test('a rejected provider configuration cannot replace the applied push timeout', async () => {
  const value = pushFixture();
  value.session.saveDocument('connect', JSON.stringify({ settings: { incoming_call_ring_timeout_millis: 60_000 } }));
  await value.controller.connect();
  value.session.resetDocuments();
  value.result({ type: 'applied', providers: { agora: { type: 'failed', error: {
    code: 'INVALID_CONFIGURATION', message: 'Invalid provider data.', providerCode: null,
  } } }, unknownProviders: [] });
  await value.controller.connect();
  await value.controller.call();
  await value.controller.askForPush('ring', 'ring-test');
  assert.equal(value.pushes[0]?.push.expires_at, 70_000);
});

test('a connect completing after disconnect cannot become the saved connected identity', async () => {
  let complete: (result: ConnectResult) => void = () => { throw new Error('No pending connect.'); };
  const pending = new Promise<ConnectResult>((resolve) => { complete = resolve; });
  const { session, controller } = fixture(() => pending);
  const connecting = controller.connect();
  await controller.disconnect();
  session.selectUser('1003');
  complete({ type: 'applied', providers: { agora: { type: 'online' } }, unknownProviders: [] });
  await connecting;
  assert.equal(session.connectionSetup().userId, '1003');
});

test('cancelling a delayed room preparation prevents a call starting later', async () => {
  let finish: (value: Record<string, unknown>) => void = () => {};
  const room = new Promise<Record<string, unknown>>((resolve) => { finish = resolve; });
  const value = fixture(async () => ({ type: 'applied', providers: {}, unknownProviders: [] }), () => room);
  const calling = value.controller.call();
  await assert.rejects(value.controller.call(), /already being prepared/);
  value.controller.cancelPreparation();
  finish({ call_id: 'late-room', provider_data: { channel_name: 'room' } });
  await assert.rejects(calling, /preparation cancelled/);
});

test('manual token renewal returns the entered token answer without generating another token', async () => {
  const value = fixture(async () => ({ type: 'applied', providers: {}, unknownProviders: [] }));
  value.session.update({ manualCredentials: true, rtmToken: 'manual-login', rtcToken: 'manual-audio' });
  value.session.connected(value.session.getSnapshot());
  const result = await value.controller.credentials({ provider: 'agora', data: { user_id: 1001, tokens: [{ scope: 'media', channel_name: 'room' }] } });
  assert.deepEqual(result, { rtm_token: 'manual-login', rtc_token: 'manual-audio' });
  assert.equal(value.credentialSetup(), null);
});

test('renewal uses the connected identity and live test controls rather than the edited setup user', async () => {
  const value = fixture(async () => ({ type: 'applied', providers: {}, unknownProviders: [] }));
  value.session.connected(value.session.getSnapshot());
  value.session.selectUser('1003');
  value.session.update({ renewalLifetime: 120 });
  await value.controller.credentials({ provider: 'agora', data: { user_id: 1001, tokens: [{ scope: 'media', channel_name: 'room' }] } });
  assert.equal(value.credentialSetup()?.userId, '1001');
  assert.equal(value.credentialSetup()?.lifetime, 120);
});

test('with Stream chosen, Stream\'s outcome decides the connect, and disconnect names Stream', async () => {
  const session = new DemoSession('1001');
  session.update({ backendMode: 'stream', providers: ['stream'] });
  const disconnected: string[] = [];
  let outcome: ConnectResult = { type: 'applied', providers: { agora: { type: 'online' } }, unknownProviders: [] };
  const controller = new CallController(() => session, { connect: async () => ({}), credentials: async () => ({}), call: async () => ({}) },
    new DemoTimeline(), new InspectorController(), {
      connect: async () => outcome, shutdown: () => {}, handlePush: () => true,
      disconnect: async (provider) => { disconnected.push(provider); return { type: 'accepted' }; },
      call: () => { throw new Error('Not calling in this test.'); },
    });
  // Agora online says nothing about Stream.
  await controller.connect();
  assert.equal(session.hasConnectedIdentity(), false);
  outcome = { type: 'applied', providers: { stream: { type: 'online' } }, unknownProviders: [] };
  await controller.connect();
  assert.equal(session.hasConnectedIdentity(), true);
  assert.equal(session.connectionSetup().backendMode, 'stream');
  await controller.disconnect();
  assert.deepEqual(disconnected, ['stream']);
  // The form may name another provider by then: the connected one is disconnected too.
  session.update({ backendMode: 'agora', providers: ['agora'] });
  await controller.disconnect();
  assert.deepEqual(disconnected, ['stream', 'agora', 'stream']);
});

test('a Stream call names its provider, and its ring push carries the call type', async () => {
  const session = new DemoSession('1001');
  session.update({ backendMode: 'stream' });
  const pushes: SimulatedPush[] = [];
  const timeline = new DemoTimeline();
  const started: Record<string, unknown>[] = [];
  const controller = new CallController(() => session, {
    connect: async () => ({}), credentials: async () => ({ user_token: 'fresh' }),
    call: async () => ({ call_id: 'stream-call', provider: 'stream', provider_data: { peer_id: '1002', stream_call_type: 'default' } }),
  }, timeline, new InspectorController(), {
    connect: async () => ({ type: 'no_data', error: { code: 'INVALID_CONFIGURATION', message: 'Unused.', providerCode: null } }),
    disconnect: async () => ({ type: 'accepted' }), shutdown: () => {}, handlePush: () => true,
    call: (data) => { started.push(data); return { context: {}, state: () => ({}) } as unknown as CallHandle; },
  }, new DemoPushSimulation(timeline, { now: () => 10_000, emit: (push) => { pushes.push(push); } }));
  await controller.call();
  assert.equal(started[0].provider, 'stream');
  assert.deepEqual(started[0].provider_data, { peer_id: '1002', stream_call_type: 'default' });
  await controller.askForPush('ring', 'stream-call');
  assert.equal(pushes[0].to, '1002');
  assert.deepEqual(pushes[0].push.provider_data, { stream_call_type: 'default' });
  const answer = await controller.credentials({ provider: 'stream', data: { user_id: '1001' } });
  assert.deepEqual(answer, { user_token: 'fresh' });
  assert.equal(timeline.getSnapshot().at(-1)?.title, 'user token');
});

test("a token request is answered from its own provider's setup, never another's", async () => {
  const session = new DemoSession('1001');
  session.update({ appId: 'app', rtmToken: 'agora-login', rtcToken: 'agora-media', channel: 'room', manualCredentials: true });
  session.connected(session.getSnapshot());
  const timeline = new DemoTimeline();
  let release: () => void = () => {};
  const held = new Promise<void>((resolve) => { release = resolve; });
  const controller = new CallController(() => session, {
    connect: async () => ({}), credentials: async () => ({}), call: async () => ({}),
  }, timeline, new InspectorController(), {
    connect: async () => { await held; return { type: 'no_data', error: { code: 'INVALID_CONFIGURATION', message: 'Unused.', providerCode: null } }; },
    disconnect: async () => ({ type: 'accepted' }), shutdown: () => {}, handlePush: () => true,
    call: () => ({ context: {}, state: () => ({}) }) as unknown as CallHandle,
  });
  // The same user starts a Stream connect, with a token typed by hand, while Agora's setup is the connected one.
  session.update({ backendMode: 'stream', streamApiKey: 'made-up-api-key', streamUserToken: 'stream-login' });
  const connecting = controller.connect();
  const agora = await controller.credentials({ provider: 'agora', data: { user_id: 1001, tokens: [{ scope: 'media', channel_name: 'room' }] } });
  assert.equal('user_token' in agora, false);
  assert.equal(agora.rtm_token, 'agora-login');
  assert.deepEqual(await controller.credentials({ provider: 'stream', data: { user_id: '1001' } }), { user_token: 'stream-login' });
  await assert.rejects(controller.credentials({ provider: 'other', data: { user_id: '1001' } }), /isn't set up for/);
  assert.equal(timeline.getSnapshot().at(-1)?.tone, 'bad');
  release();
  await connecting;
});

test("End as backend uses the call's own provider, whatever the form names by then", async () => {
  const session = new DemoSession('1001');
  session.update({ backendMode: 'stream' });
  const ended: unknown[][] = [];
  const controller = new CallController(() => session, {
    connect: async () => ({}), credentials: async () => ({}), call: async () => ({}),
    endCall: async (...sent) => { ended.push(sent); return {}; },
  }, new DemoTimeline(), new InspectorController(), {
    connect: async () => ({ type: 'no_data', error: { code: 'INVALID_CONFIGURATION', message: 'Unused.', providerCode: null } }),
    disconnect: async () => ({ type: 'accepted' }), shutdown: () => {}, handlePush: () => true,
    call: () => ({ context: {}, state: () => ({}) }) as unknown as CallHandle,
  });
  const call = { callId: 'stream-call', context: { call: { provider: 'stream', providerData: { peer_id: '1002', stream_call_type: 'default' } } } } as unknown as CallHandle;
  await controller.endAsBackend(call);
  // A Stream call goes on after the form changes to Agora: its end still goes to Stream's backend.
  session.update({ backendMode: 'agora' });
  await controller.endAsBackend(call);
  assert.deepEqual(ended, [
    ['stream', 'stream-call', { peer_id: '1002', stream_call_type: 'default' }],
    ['stream', 'stream-call', { peer_id: '1002', stream_call_type: 'default' }],
  ]);
});

/** A phone that picked both providers, with Agora on screen, and a backend that makes a call on whichever is asked. */
function twoProviders() {
  const session = new DemoSession('1001');
  session.connected(session.getSnapshot());
  const timeline = new DemoTimeline();
  const inspector = new InspectorController();
  const started: Record<string, unknown>[] = [];
  const credentialSetups: DemoSettings[] = [];
  let calls = 0;
  const callSetups: DemoSettings[] = [];
  const controller = new CallController(() => session, {
    connect: async () => ({ settings: {}, providers: [{ provider: 'agora', provider_data: { app_id: 'made-up-app', rtm_token: 'login' } }] }),
    connectEntry: async (_setup, mode) => ({ provider: mode, provider_data: { api_key: 'made-up-key', user_token: 'login' } }),
    credentials: async (setup: DemoSettings) => { credentialSetups.push(setup); return setup.backendMode === 'stream' ? { user_token: 'fresh' } : { rtm_token: 'fresh', rtc_token: 'fresh' }; },
    call: async (setup: DemoSettings) => { callSetups.push(setup); return { call_id: `call-${++calls}`, provider: setup.backendMode,
      provider_data: setup.backendMode === 'stream' ? { peer_id: '1002', stream_call_type: 'default', user_token: 'login' } : { peer_id: 1002, channel_name: 'room', rtc_token: 'media' } }; },
  }, timeline, inspector, {
    connect: async () => ({ type: 'applied', providers: {}, unknownProviders: [] }),
    disconnect: async () => ({ type: 'accepted' }), shutdown: () => {}, handlePush: () => true,
    call: (data) => { started.push(data); return { callId: data.call_id, context: { call: { provider: data.provider } }, state: () => ({}) } as unknown as CallHandle; },
  });
  const event = (type: 'call_connected' | 'call_failed', index: number) => ({ type, handle: { callId: started[index].call_id, context: { call: { provider: started[index].provider } } },
    error: { code: 'PROVIDER_FAILURE', message: 'Made up.', providerCode: null }, durationSeconds: 0 }) as unknown as Parameters<CallController['onEvent']>[0];
  const settle = () => new Promise((resolve) => setTimeout(resolve, 0));
  return { session, controller, started, inspector, timeline, credentialSetups, callSetups, event, settle };
}

test('the connect data lists every picked provider, and a bad-token switch spoils only its own', async () => {
  const value = twoProviders();
  const both = await value.controller.connectData({ callingSdkVersion: 'test', providers: [] });
  assert.deepEqual((both.providers as { provider: string }[]).map((entry) => entry.provider), ['agora', 'stream']);
  value.session.update({ badTokens: ['stream'] });
  const spoiled = await value.controller.connectData({ callingSdkVersion: 'test', providers: [] });
  assert.deepEqual(spoiled.providers, [{ provider: 'agora', provider_data: { app_id: 'made-up-app', rtm_token: 'login' } },
    { provider: 'stream', provider_data: { api_key: 'made-up-key', user_token: 'invalid' } }]);
});

test('a token request for the other picked provider gets tokens the backend makes for the same user', async () => {
  const value = twoProviders();
  // The token document is Agora's. It never answers Stream.
  value.session.saveDocument('tokens', JSON.stringify({ rtm_token: 'edited' }));
  assert.deepEqual(await value.controller.credentials({ provider: 'stream', data: { user_id: '1001' } }), { user_token: 'fresh' });
  assert.equal(value.credentialSetups[0].backendMode, 'stream');
  assert.equal(value.credentialSetups[0].userId, '1001');
  assert.deepEqual(await value.controller.credentials({ provider: 'agora', data: { user_id: 1001 } }), { rtm_token: 'edited' });
  value.session.update({ badTokens: ['stream'] });
  assert.equal((await value.controller.credentials({ provider: 'stream', data: { user_id: '1001' } })).user_token, 'invalid');
  // A provider this phone didn't pick is still refused.
  value.session.connected({ ...value.session.getSnapshot(), providers: ['agora'] });
  await assert.rejects(value.controller.credentials({ provider: 'stream', data: { user_id: '1001' } }), /isn't set up for/);
});

test('a call goes on the provider its button names, or on the one the split picks', async () => {
  const value = twoProviders();
  // The call document is Agora's. A Stream call never reads it.
  value.session.saveDocument('call', JSON.stringify({ provider_data: { channel_name: 'edited-room' } }));
  await value.controller.call('stream');
  assert.equal(value.started[0].provider, 'stream');
  assert.deepEqual(value.started[0].provider_data, { peer_id: '1002', stream_call_type: 'default', user_token: 'login' });
  await value.controller.call();
  assert.equal(value.started[1].provider, 'agora');
  assert.equal((value.started[1].provider_data as { channel_name: string }).channel_name, 'edited-room');
  value.session.update({ splitPercent: 0, badTokens: ['stream'] });
  await value.controller.call('split');
  assert.equal(value.started[2].provider, 'stream');
  assert.equal((value.started[2].provider_data as { user_token: string }).user_token, 'invalid');
});

test('with backup on, a call that fails on its provider is made again, once, on the other', async () => {
  const value = twoProviders();
  await value.controller.call('agora');
  // Off: nothing happens.
  value.controller.onEvent(value.event('call_failed', 0));
  await value.settle();
  assert.equal(value.started.length, 1);
  value.session.update({ backup: true });
  await value.controller.call('agora');
  value.controller.onEvent(value.event('call_failed', 1));
  await value.settle();
  assert.equal(value.started.length, 3);
  assert.equal(value.started[2].provider, 'stream');
  assert.notEqual(value.started[2].call_id, value.started[1].call_id);
  assert.equal(value.inspector.getSnapshot().message, 'The call failed on agora. The backend called again on stream.');
  // The backup fails too: it gets no backup of its own.
  value.controller.onEvent(value.event('call_failed', 2));
  await value.settle();
  assert.equal(value.started.length, 3);
});

test('no backup for a call that connected, or on a phone that picked one provider', async () => {
  const value = twoProviders();
  value.session.update({ backup: true });
  await value.controller.call('agora');
  value.controller.onEvent(value.event('call_connected', 0));
  value.controller.onEvent(value.event('call_failed', 0));
  await value.settle();
  assert.equal(value.started.length, 1);
  value.session.connected({ ...value.session.getSnapshot(), providers: ['agora'] });
  await value.controller.call('agora');
  value.controller.onEvent(value.event('call_failed', 1));
  await value.settle();
  assert.equal(value.started.length, 2);
});

test("a token request for a user who is connecting is never answered from another user's connected setup", async () => {
  const session = new DemoSession('1001');
  session.update({ appId: 'app', rtmToken: 'agora-login', rtcToken: 'agora-media', channel: 'room', manualCredentials: true });
  session.connected(session.getSnapshot());
  let release: () => void = () => {};
  const held = new Promise<void>((resolve) => { release = resolve; });
  const asked: DemoSettings[] = [];
  const controller = new CallController(() => session, {
    connect: async () => ({}), call: async () => ({}),
    credentials: async (setup: DemoSettings) => { asked.push(setup); return { rtm_token: `made-for-${setup.userId}` }; },
  }, new DemoTimeline(), new InspectorController(), {
    connect: async () => { await held; return { type: 'no_data', error: { code: 'INVALID_CONFIGURATION', message: 'Unused.', providerCode: null } }; },
    disconnect: async () => ({ type: 'accepted' }), shutdown: () => {}, handlePush: () => true,
    call: () => ({ context: {}, state: () => ({}) }) as unknown as CallHandle,
  });
  // User 1001 is connected on Agora. User 1003 starts to connect, with Stream on screen and Agora picked too.
  session.update({ userId: '1003', backendMode: 'stream', providers: ['stream', 'agora'], manualCredentials: false });
  const connecting = controller.connect();
  const answer = await controller.credentials({ provider: 'agora', data: { user_id: 1003 } });
  assert.equal(answer.rtm_token, 'made-for-1003');
  assert.deepEqual([asked[0].userId, asked[0].backendMode, asked[0].rtmToken], ['1003', 'agora', '']);
  // The connected user's own request still gets that user's setup.
  assert.equal((await controller.credentials({ provider: 'agora', data: { user_id: 1001 } })).rtm_token, 'agora-login');
  release();
  await connecting;
});

test("a backup call goes to the failed call's partner, though another is picked by then", async () => {
  const value = twoProviders();
  value.session.update({ backup: true });
  await value.controller.call('agora');
  const partner = value.callSetups[0].partnerId;
  value.session.choosePartner('1004');
  assert.notEqual(value.session.getSnapshot().partnerId, partner);
  value.controller.onEvent(value.event('call_failed', 0));
  await value.settle();
  assert.equal(value.started[1].provider, 'stream');
  assert.equal(value.callSetups[1].partnerId, partner);
  // A new call is to the partner on screen.
  await value.controller.call('agora');
  assert.equal(value.callSetups[2].partnerId, '1004');
});

test('a call that fails while the next one is being prepared gets no backup, and the next one goes on', async () => {
  const value = twoProviders();
  value.session.update({ backup: true });
  await value.controller.call('agora');
  // The tester calls again. The backend hasn't answered yet when the first call fails.
  const next = value.controller.call('agora');
  value.controller.onEvent(value.event('call_failed', 0));
  await next;
  await value.settle();
  assert.deepEqual(value.started.map((call) => call.provider), ['agora', 'agora']);
});

test('a call whose edited document names another recipient gets no backup', async () => {
  const value = twoProviders();
  value.session.update({ backup: true });
  value.session.documents.save('call', JSON.stringify({ call_id: 'call-1', provider: 'agora', provider_data: { peer_id: 1004, channel_name: 'room', rtc_token: 'media' } }));
  await value.controller.call('agora');
  assert.equal((value.started[0].provider_data as { peer_id: number }).peer_id, 1004);
  value.controller.onEvent(value.event('call_failed', 0));
  await value.settle();
  // The demo can't tell who 1004 is on the other provider, so it doesn't call the partner on screen instead.
  assert.equal(value.started.length, 1);
});
