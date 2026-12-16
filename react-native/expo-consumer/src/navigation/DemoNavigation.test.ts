import assert from 'node:assert/strict';
import test from 'node:test';
import { backRequest, sessionRoute, showAppCallScreen } from './DemoNavigation.ts';

test('calls take priority and reconnecting keeps a previously connected lobby', () => {
  assert.equal(sessionRoute('credentials', true, 'CONNECTED', true), 'call');
  assert.equal(sessionRoute('lobby', false, 'RECONNECTING', true), 'lobby');
  assert.equal(sessionRoute('credentials', false, 'CONNECTING', true), 'connecting');
  assert.equal(sessionRoute('call', false, 'DISCONNECTED', true), 'credentials');
  assert.equal(sessionRoute('credentials', false, 'DISCONNECTED', false), 'users');
});

test('back confirms the current call or connection and otherwise returns to user selection', () => {
  assert.equal(backRequest('call', true, 'CONNECTED'), 'end-call');
  assert.equal(backRequest('lobby', false, 'CONNECTED'), 'disconnect');
  assert.equal(backRequest('connecting', false, 'CONNECTING'), 'cancel-connect');
  assert.equal(backRequest('credentials', false, 'DISCONNECTED'), 'users');
  assert.equal(backRequest('users', false, 'DISCONNECTED'), 'exit');
});

test('system presentation hides only the incoming app screen and hands over after answer', () => {
  assert.equal(showAppCallScreen('INCOMING', true), false);
  assert.equal(showAppCallScreen('INCOMING', false), true);
  assert.equal(showAppCallScreen('CONNECTING', true), true);
  assert.equal(showAppCallScreen('IN_CALL', true), true);
});
