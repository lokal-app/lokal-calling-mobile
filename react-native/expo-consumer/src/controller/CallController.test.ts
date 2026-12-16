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
