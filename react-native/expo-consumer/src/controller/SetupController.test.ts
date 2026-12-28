import assert from 'node:assert/strict';
import test from 'node:test';
import { DemoSession } from './DemoSession.ts';
import { SetupController } from './SetupController.ts';

test('a late credential result cannot overwrite the newly selected user', async () => {
  const session = new DemoSession('1001');
  let finish: (value: Record<string, unknown>) => void = () => {};
  const pending = new Promise<Record<string, unknown>>((resolve) => { finish = resolve; });
  const backend = { connect: async (setup: { userId: string }) => setup.userId === '1001' ? pending : {
    providers: [{ provider_data: { app_id: 'new', rtm_token: '1003-token' } }],
  } };
  const setup = new SetupController(() => session, backend);
  const first = setup.selectUser('1001');
  await setup.selectUser('1003');
  finish({ providers: [{ provider_data: { app_id: 'old', rtm_token: '1001-token' } }] });
  await first;
  assert.equal(session.getSnapshot().rtmToken, '1003-token');
  assert.equal(session.getSnapshot().userId, '1003');
});

test('failed credentials can be retried', async () => {
  const session = new DemoSession('1001');
  let failing = true;
  const backend = { connect: async () => {
    if (failing) throw new Error('Token refused');
    return { providers: [{ provider_data: { app_id: 'app', rtm_token: 'fresh' } }] };
  } };
  const setup = new SetupController(() => session, backend);
  await setup.selectUser('1001');
  assert.deepEqual(setup.getSnapshot().steps.map((step) => step.state), ['done', 'failed']);
  assert.match(setup.problem() ?? '', /Get credentials/);
  failing = false;
  await setup.retry();
  assert.equal(setup.getSnapshot().steps[1].state, 'done');
  assert.equal(session.getSnapshot().rtmToken, 'fresh');
  assert.equal(setup.problem(), null);
});

test('a credential result that comes after a change of provider is dropped', async () => {
  const session = new DemoSession('1001');
  let finish: (value: Record<string, unknown>) => void = () => {};
  const backend = { connect: async () => new Promise<Record<string, unknown>>((resolve) => { finish = resolve; }) };
  const setup = new SetupController(() => session, backend);
  const preparing = setup.selectUser('1001');
  setup.changeMode('stream');
  finish({ providers: [{ provider_data: { app_id: 'old', rtm_token: 'old-token' } }] });
  await preparing;
  assert.equal(session.getSnapshot().rtmToken, '');
  assert.deepEqual(setup.getSnapshot(), { selected: false, steps: [] });
});

test('credentials entered by hand need no backend', async () => {
  const session = new DemoSession('1001');
  const setup = new SetupController(() => session, { connect: async () => { throw new Error('must not call the backend'); } });
  session.update({ manualCredentials: true });
  await setup.selectUser('1002');
  // Choosing a user starts from generated credentials again.
  assert.equal(setup.getSnapshot().steps[1].state, 'failed');
  setup.setManual(true);
  assert.equal(setup.getSnapshot().steps[1].detail, 'Entered by hand');
  setup.edit('appId', 'app');
  setup.edit('rtmToken', 'manual-token');
  assert.equal(setup.problem(), null);
});

test("Stream setup keeps the backend's API key and user token, and a change of provider clears them", async () => {
  const session = new DemoSession('1001');
  const backend = { connect: async () => ({ providers: [{ provider: 'stream',
    provider_data: { api_key: 'made-up-api-key', user_id: '1001', user_token: 'made-up-user-token' } }] }) };
  const setup = new SetupController(() => session, backend);
  setup.changeMode('stream');
  assert.equal(setup.getSnapshot().selected, false);
  await setup.selectUser('1001');
  assert.equal(setup.getSnapshot().steps[0].title, 'User on Stream');
  assert.equal(session.getSnapshot().streamApiKey, 'made-up-api-key');
  assert.equal(session.getSnapshot().streamUserToken, 'made-up-user-token');
  assert.equal(setup.problem(), null);
  setup.changeMode('agora');
  assert.equal(session.getSnapshot().streamUserToken, '');
  assert.match(setup.problem() ?? '', /Get credentials/);
});

test('Stream setup fails when the backend gives no token', async () => {
  const session = new DemoSession('1001');
  session.update({ backendMode: 'stream' });
  const backend = { connect: async () => ({ providers: [{ provider: 'stream', provider_data: { api_key: 'made-up-api-key' } }] }) };
  const setup = new SetupController(() => session, backend);
  await setup.selectUser('1002');
  const step = setup.getSnapshot().steps.find((it) => it.kind === 'credentials');
  assert.equal(step?.state, 'failed');
  assert.match(step?.detail ?? '', /no API key or token/);
});

test('a changed channel makes new credentials, and a token says how long it lasts', async () => {
  const session = new DemoSession('1001');
  const channels: string[] = [];
  const backend = { connect: async (setup: { channel: string }) => {
    channels.push(setup.channel);
    return { providers: [{ provider_data: { app_id: 'app', rtm_token: `token-for-${setup.channel}` } }] };
  } };
  const setup = new SetupController(() => session, backend);
  await setup.selectUser('1001');
  assert.equal(setup.getSnapshot().steps[1].detail, 'Issued, lasts 1 hour');
  setup.edit('channel', 'my-room');
  await new Promise((resolve) => setTimeout(resolve, 0));
  assert.deepEqual(channels, ['rn-audio-demo', 'my-room']);
  assert.equal(session.getSnapshot().rtmToken, 'token-for-my-room');
  // A token typed by hand is not a setting: nothing is made again.
  setup.setManual(true);
  setup.edit('channel', 'other-room');
  setup.edit('rtmToken', 'typed');
  await new Promise((resolve) => setTimeout(resolve, 0));
  assert.equal(channels.length, 2);
});

test('a change of the second provider leaves the credentials being made alone', async () => {
  const session = new DemoSession('1001');
  let finish: (value: Record<string, unknown>) => void = () => {};
  const backend = { connect: async () => new Promise<Record<string, unknown>>((resolve) => { finish = resolve; }) };
  const setup = new SetupController(() => session, backend);
  const preparing = setup.selectUser('1001');
  assert.equal(setup.getSnapshot().steps[1].state, 'working');
  // Stream, the second provider, is dropped: Agora stays on screen.
  setup.toggleProvider('stream');
  assert.equal(session.getSnapshot().backendMode, 'agora');
  finish({ providers: [{ provider_data: { app_id: 'app', rtm_token: 'fresh' } }] });
  await preparing;
  assert.equal(setup.getSnapshot().steps[1].state, 'done');
  assert.equal(session.getSnapshot().rtmToken, 'fresh');
  assert.equal(setup.problem(), null);
});

test('dropping the provider on screen drops the credentials being made', async () => {
  const session = new DemoSession('1001');
  let finish: (value: Record<string, unknown>) => void = () => {};
  const backend = { connect: async () => new Promise<Record<string, unknown>>((resolve) => { finish = resolve; }) };
  const setup = new SetupController(() => session, backend);
  const preparing = setup.selectUser('1001');
  setup.toggleProvider('agora');
  assert.equal(session.getSnapshot().backendMode, 'stream');
  finish({ providers: [{ provider_data: { app_id: 'old', rtm_token: 'old-token' } }] });
  await preparing;
  assert.equal(session.getSnapshot().rtmToken, '');
  assert.deepEqual(setup.getSnapshot(), { selected: false, steps: [] });
});
