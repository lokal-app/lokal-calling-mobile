import assert from 'node:assert/strict';
import test from 'node:test';
import type { CallState, ProviderConnection } from '@lokal-dev/react-native-calling';
import { displayStatus, failureText } from './DemoStatus.ts';

const state = (status: CallState['status']): CallState => ({ status, microphoneMuted: false, audioRoute: 'EARPIECE', audioDevices: [], connectedAtMillis: null,
  peer: 'NONE', onHold: false, systemIncomingCallVisible: false });
const connection = (over: Partial<ProviderConnection> = {}): ProviderConnection => ({ state: 'CONNECTED', error: null, ...over });
const lost = { code: 'CONNECTION_LOST' as const, message: 'The connection was lost.' } as NonNullable<ProviderConnection['error']>;

test('with no call the line tells the connection', () => {
  assert.deepEqual(displayStatus(state({ type: 'idle' }), connection(), 'Agora'), { text: 'Ready to call your test partner.', isError: false });
  assert.equal(displayStatus(state({ type: 'idle' }), connection({ state: 'DISCONNECTED' }), 'Agora').text, 'Connect both devices to start.');
  assert.equal(displayStatus(state({ type: 'idle' }), connection({ state: 'CONNECTING' }), 'Stream').text, 'Connecting to Stream…');
  assert.equal(displayStatus(state({ type: 'idle' }), connection({ state: 'RECONNECTING' }), 'Agora').text, 'Reconnecting to Agora… A call made now waits for it.');
});

test('a failed connection or call is an error, and an ended call says why', () => {
  assert.deepEqual(displayStatus(state({ type: 'idle' }), connection({ state: 'DISCONNECTED', error: lost }), 'Agora'), { text: 'The connection was lost.', isError: true });
  assert.deepEqual(displayStatus(state({ type: 'failed', error: lost }), connection(), 'Agora'), { text: 'The connection was lost.', isError: true });
  assert.deepEqual(displayStatus(state({ type: 'ended', reason: 'BUSY' }), connection(), 'Agora'), { text: 'Partner is busy.', isError: false });
  assert.equal(displayStatus(state({ type: 'ended', reason: 'LOCAL_HANGUP' }), connection(), 'Agora').text, 'Call ended.');
  // An ended call comes first, as in the Compose demo: the header's chip shows the connection's error.
  assert.deepEqual(displayStatus(state({ type: 'ended', reason: 'LOCAL_HANGUP' }), connection({ state: 'DISCONNECTED', error: lost }), 'Agora'), { text: 'Call ended.', isError: false });
  assert.equal(displayStatus(state({ type: 'ongoing', phase: 'PREPARING' }), connection(), 'Agora').text, 'Preparing call…');
  assert.equal(displayStatus(state({ type: 'ongoing', phase: 'IN_CALL' }), connection({ error: lost }), 'Agora').isError, false);
});

test('a thrown error shows its own message', () => {
  assert.equal(failureText('connect()', new Error('No route')), 'connect() failed: No route');
  assert.equal(failureText('connect()', new Error(' ')), 'connect() failed with no message. The log has the details.');
});
