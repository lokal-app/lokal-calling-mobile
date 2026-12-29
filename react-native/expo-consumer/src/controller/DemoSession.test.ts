import assert from 'node:assert/strict';
import test from 'node:test';

import { DemoSession } from './DemoSession.ts';

test('switching users clears user-specific test data and chooses their partner', () => {
  const session = new DemoSession('1001');
  session.documents.save('tokens', '{"rtm_token":"other-user-token"}');
  session.selectUser('1003');
  assert.equal(session.getSnapshot().userId, '1003');
  assert.equal(session.getSnapshot().partnerId, '1004');
  assert.deepEqual(session.documents.edits(), {});
});

test('changing the form cannot change the identity used by automatic reconnects', () => {
  const session = new DemoSession('1001');
  session.connected(session.getSnapshot());
  session.selectUser('1003');
  assert.equal(session.connectionSetup().userId, '1001');
  assert.equal(session.getSnapshot().userId, '1003');
});

test('persisted users and connected identity are restored before a headless request', () => {
  const session = new DemoSession('1001');
  session.addUser('2001', 'Asha');
  session.selectUser('2001');
  session.setLifetime(120);
  session.connected(session.getSnapshot());
  const restored = new DemoSession('1002', session.saved());
  assert.equal(restored.connectionSetup().userId, '2001');
  assert.equal(restored.connectionSetup().lifetime, 120);
  assert.equal(restored.users.nameOf('2001'), 'Asha');
  assert.equal(restored.getSnapshot().partnerId, '1001');
});

test('the accept check switches are kept, and invalid saved ones are ignored', () => {
  const session = new DemoSession('1001');
  session.update({ stepHandler: true, stepMode: 'sequential', stepReply: 'never', stepDelaySeconds: 15 });
  const restored = new DemoSession('1001', session.saved()).getSnapshot();
  assert.deepEqual([restored.stepHandler, restored.stepMode, restored.stepReply, restored.stepDelaySeconds], [true, 'sequential', 'never', 15]);
  const invalid = new DemoSession('1001', { stepHandler: 'yes', stepMode: 'serial', stepReply: 'maybe', stepDelaySeconds: 4 }).getSnapshot();
  assert.deepEqual([invalid.stepHandler, invalid.stepMode, invalid.stepReply, invalid.stepDelaySeconds], [false, 'parallel', 'go', 3]);
});

test('invalid saved data and unsupported lifetimes do not corrupt the session', () => {
  const session = new DemoSession('1002', { userId: null, lifetime: 'wrong' });
  assert.equal(session.getSnapshot().userId, '1002');
  assert.throws(() => session.setLifetime(Number.NaN));
  assert.throws(() => session.setLifetime(59));
  assert.throws(() => session.setLifetime(86401));
});

test('a refused lifetime leaves the token edits alone', () => {
  const session = new DemoSession('1001');
  session.saveDocument('tokens', '{"edited":true}');
  assert.throws(() => session.setLifetime(59));
  assert.ok('tokens' in session.documents.edits());
  session.setLifetime(120);
  assert.ok(!('tokens' in session.documents.edits()));
});

test('the user this phone last connected as cannot be removed', () => {
  const session = new DemoSession('1001');
  session.addUser('2001', 'Asha');
  session.selectUser('2001');
  session.connected(session.getSnapshot());
  session.selectUser('1003');
  assert.throws(() => session.removeUser('2001'), /Connect as another user/);
  assert.ok(session.users.has('2001'));
});

test('a saved Stream choice is restored, and an unknown one falls back to Agora', () => {
  const saved = new DemoSession('1001');
  saved.update({ backendMode: 'stream' });
  assert.equal(new DemoSession('1001', saved.saved()).getSnapshot().backendMode, 'stream');
  assert.equal(new DemoSession('1001', { backendMode: 'another' }).getSnapshot().backendMode, 'agora');
});

test('picking providers keeps their order, and the first one picked is the one on screen', () => {
  const session = new DemoSession('1001');
  assert.deepEqual(session.getSnapshot().providers, ['agora', 'stream']);
  session.update({ rtmToken: 'login', backup: true });
  session.saveDocument('tokens', '{}');
  // Dropping the second one changes nothing on screen, and turns the backup off.
  assert.equal(session.toggleProvider('stream'), false);
  assert.deepEqual(session.getSnapshot().providers, ['agora']);
  assert.equal(session.getSnapshot().backup, false);
  assert.equal(session.getSnapshot().rtmToken, 'login');
  // None picked: the form stays as it was.
  assert.equal(session.toggleProvider('agora'), false);
  assert.deepEqual(session.getSnapshot().providers, []);
  // Stream first: the form and the test data start again for it.
  assert.equal(session.toggleProvider('stream'), true);
  assert.equal(session.toggleProvider('agora'), false);
  assert.deepEqual(session.getSnapshot().providers, ['stream', 'agora']);
  assert.equal(session.getSnapshot().backendMode, 'stream');
  assert.equal(session.getSnapshot().rtmToken, '');
  assert.deepEqual(session.documents.edits(), {});
  const restored = new DemoSession('1001', JSON.parse(JSON.stringify(session.saved()))).getSnapshot();
  assert.deepEqual(restored.providers, ['stream', 'agora']);
  assert.equal(restored.backendMode, 'stream');
  // An older build saved only the provider on screen.
  assert.deepEqual(new DemoSession('1001', { backendMode: 'stream' }).getSnapshot().providers, ['stream', 'agora']);
});

test('a new user needs an ID every picked provider takes', () => {
  const session = new DemoSession('1001');
  assert.throws(() => session.addUser('alice', ''), /Agora needs a number/);
  assert.throws(() => session.addUser('007', ''), /Agora needs a number/);
  assert.throws(() => session.addUser('4294967296', ''), /Agora needs a number/);
  session.addUser('2001', '');
  // With Stream alone, any ID will do.
  session.toggleProvider('agora');
  session.addUser('alice', '');
  assert.equal(session.users.has('alice'), true);
});
