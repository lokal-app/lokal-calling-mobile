import assert from 'node:assert/strict';
import test from 'node:test';
import { DemoSession } from './DemoSession.ts';
import { SetupController } from './SetupController.ts';

test('a late credential result cannot overwrite the newly selected user', async () => {
  const session = new DemoSession('1001');
  let finish: (value: Record<string, unknown>) => void = () => {};
  const pending = new Promise<Record<string, unknown>>((resolve) => { finish = resolve; });
  const backend = { userReady: async () => ({ ready: true }), createUser: async () => ({}),
    connect: async (setup: { userId: string }) => setup.userId === '1001' ? pending : {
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

test('strict setup waits for user creation and can retry failed credentials', async () => {
  const session = new DemoSession('1001');
  session.update({ backendMode: 'agora-strict' });
  let created = false;
  let failing = true;
  const backend = { userReady: async () => ({ ready: created }), createUser: async () => { created = true; return {}; },
    connect: async () => { if (failing) throw new Error('Token refused'); return { providers: [{ provider_data: { app_id: 'app', rtm_token: 'fresh' } }] }; } };
  const setup = new SetupController(() => session, backend);
  await setup.selectUser('1001');
  assert.equal(setup.getSnapshot().statuses['1001'].state, 'missing');
  await setup.createUser('1001');
  assert.equal(setup.getSnapshot().steps.find((step) => step.kind === 'credentials')?.state, 'failed');
  failing = false;
  await setup.prepare();
  assert.equal(session.getSnapshot().rtmToken, 'fresh');
  assert.equal(setup.problem(), null);
});

test('Retry creates the user again when its creation failed', async () => {
  const session = new DemoSession('1001');
  session.update({ backendMode: 'agora-strict' });
  let created = false;
  let refusing = true;
  const backend = { userReady: async () => ({ ready: created }),
    createUser: async () => { if (refusing) throw new Error('The backend refused to create the user.'); created = true; return {}; },
    connect: async () => ({ providers: [{ provider_data: { app_id: 'app', rtm_token: 'fresh' } }] }) };
  const setup = new SetupController(() => session, backend);
  await setup.selectUser('1001');
  await setup.createUser('1001');
  assert.equal(setup.getSnapshot().steps.find((step) => step.kind === 'user')?.state, 'failed');
  refusing = false;
  await setup.retry();
  assert.equal(setup.getSnapshot().statuses['1001'].state, 'ready');
  assert.equal(session.getSnapshot().rtmToken, 'fresh');
  // Nothing failed now: Retry runs the setup steps again.
  await setup.retry();
  assert.equal(setup.getSnapshot().steps.find((step) => step.kind === 'user')?.state, 'done');
});

function deferred<T>() {
  let resolve: (value: T) => void = () => {};
  const promise = new Promise<T>((finish) => { resolve = finish; });
  return { promise, resolve };
}

test('selecting or deselecting a user does not strand other user checks or creation', async () => {
  const session = new DemoSession('1001');
  session.update({ backendMode: 'agora-strict' });
  const check = deferred<{ ready: boolean }>();
  const create = deferred<Record<string, unknown>>();
  const setup = new SetupController(() => session, {
    userReady: async ({ userId }) => userId === '1002' ? check.promise : { ready: false },
    createUser: async () => create.promise, connect: async () => ({}),
  });
  const checking = setup.checkUsers();
  const creating = setup.createUser('1003');
  await setup.selectUser('1001');
  setup.deselect();
  check.resolve({ ready: true }); create.resolve({});
  await Promise.all([checking, creating]);
  assert.equal(setup.getSnapshot().statuses['1002'].state, 'ready');
  assert.equal(setup.getSnapshot().statuses['1003'].state, 'ready');
});

test('older user checks cannot overwrite a successful newer create', async () => {
  const session = new DemoSession('1001');
  session.update({ backendMode: 'agora-strict' });
  const check = deferred<{ ready: boolean }>();
  const setup = new SetupController(() => session, {
    userReady: async () => check.promise, createUser: async () => ({}), connect: async () => ({}),
  });
  const checking = setup.checkUsers();
  await setup.createUser('1002');
  check.resolve({ ready: false }); await checking;
  assert.equal(setup.getSnapshot().statuses['1002'].state, 'ready');
});

test('switching backend mode ignores delayed statuses from the previous mode', async () => {
  const session = new DemoSession('1001');
  session.update({ backendMode: 'agora-strict' });
  const check = deferred<{ ready: boolean }>();
  const setup = new SetupController(() => session, {
    userReady: async () => check.promise, createUser: async () => ({}), connect: async () => ({}),
  });
  const checking = setup.checkUsers();
  setup.changeMode('agora');
  check.resolve({ ready: true }); await checking;
  assert.deepEqual(setup.getSnapshot().statuses, {});
});

test('a user created while a newer status check runs is still shown as ready', async () => {
  const session = new DemoSession('1001');
  session.update({ backendMode: 'agora-strict' });
  let created = false;
  let finishCreate: () => void = () => {};
  const creating = new Promise<void>((resolve) => { finishCreate = resolve; });
  const backend = { userReady: async () => ({ ready: created }),
    createUser: async () => { await creating; created = true; return {}; },
    connect: async () => ({ providers: [{ provider_data: { app_id: 'app', rtm_token: 'fresh' } }] }) };
  const setup = new SetupController(() => session, backend);
  await setup.selectUser('1001');
  const creation = setup.createUser('1001');
  // The Users screen checks every user again while the creation is still on its way.
  await setup.checkUsers();
  finishCreate();
  await creation;
  assert.equal(setup.getSnapshot().statuses['1001'].state, 'ready');
  assert.equal(session.getSnapshot().rtmToken, 'fresh');
});
