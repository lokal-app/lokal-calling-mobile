import assert from 'node:assert/strict';
import test from 'node:test';
import type { CallState, ProviderConnection } from '@lokal-dev/react-native-calling';
import { DemoTimeline } from '../timeline/DemoTimeline.ts';
import { alsoConnectsNote, headerMetrics, headerText, settingsReadout, statusChips } from './HeaderText.ts';

const state = (status: CallState['status'], over: Partial<CallState> = {}): CallState => ({ status, microphoneMuted: false, audioRoute: 'EARPIECE', audioDevices: [],
  connectedAtMillis: null, peer: 'NONE', onHold: false, systemIncomingCallVisible: false, ...over });
const connection = (over: Partial<ProviderConnection> = {}): ProviderConnection => ({ state: 'CONNECTED', error: null, ...over });
const lost = { code: 'CONNECTION_LOST' as const, message: 'The connection was lost.' } as NonNullable<ProviderConnection['error']>;
const user = { id: '1001', name: 'User A' };

test('each screen has its title, and the lobby its providers and Disconnect', () => {
  assert.deepEqual(headerText('users', user, ['Agora', 'Stream'], ''), { title: 'Two phones, one call', subtitle: 'Choose this device’s user.', back: 'Back' });
  assert.deepEqual(headerText('credentials', user, ['Agora'], ''), { title: 'User A · 1001', subtitle: 'Review or edit the credentials before connecting.', back: 'Back' });
  assert.deepEqual(headerText('connecting', user, ['Agora', 'Stream'], ''), { title: 'Connecting User A', subtitle: 'Signing in to Agora and Stream…', back: 'Back' });
  assert.deepEqual(headerText('lobby', user, ['Agora', 'Stream'], 'channel room'), { title: 'User A · 1001', subtitle: 'Agora + Stream', back: 'Disconnect' });
  assert.equal(headerText('lobby', user, ['Agora'], 'channel room').subtitle, 'Agora · channel room');
});

test('the lobby counts the connection, the calls and the entries', () => {
  const timeline = new DemoTimeline();
  timeline.record('event', 'outgoing_call', {}, 'call-1');
  timeline.record('event', 'call_ended', {}, 'call-1');
  timeline.record('state', 'currentCall.state', {}, 'call-2');
  timeline.record('log', 'debug');
  assert.deepEqual(headerMetrics(connection(), timeline.getSnapshot()), [
    { value: 'Online', label: 'connection' }, { value: '1', label: 'calls' }, { value: '4', label: 'entries' }]);
  assert.equal(headerMetrics(connection({ state: 'RECONNECTING' }), [])[0].value, 'reconnecting');
});

test('the chips say the connection, the call and where sound starts', () => {
  assert.deepEqual(statusChips(connection(), state({ type: 'idle' }), false), [
    { label: 'connected', tone: 'good' }, { label: 'no call', tone: 'neutral' }, { label: 'starts on earpiece', tone: 'neutral' }]);
  assert.deepEqual(statusChips(connection({ state: 'DISCONNECTED', error: lost }), state({ type: 'ended', reason: 'LOCAL_HANGUP' }), true), [
    { label: 'offline · CONNECTION_LOST', tone: 'bad' }, { label: 'ended · LOCAL_HANGUP', tone: 'neutral' }, { label: 'starts on speaker', tone: 'neutral' }]);
  assert.equal(statusChips(connection({ state: 'DISCONNECTED' }), state({ type: 'failed', error: lost }), false)[0].label, 'offline');
  assert.deepEqual(statusChips(connection(), state({ type: 'failed', error: lost }), false)[1], { label: 'failed · CONNECTION_LOST', tone: 'bad' });
});

test('a call in progress adds its phase, holds, microphone and route', () => {
  const chips = statusChips(connection({ state: 'RECONNECTING' }), state({ type: 'ongoing', phase: 'RECONNECTING' },
    { onHold: true, peer: 'ON_HOLD', microphoneMuted: true, audioRoute: 'WIRED_HEADSET' }), false);
  assert.deepEqual(chips.map((chip) => chip.label), ['reconnecting', 'RECONNECTING', 'on hold · phone call', "they're on hold", 'muted', 'sound · wired headset']);
  assert.deepEqual(chips.map((chip) => chip.tone), ['warn', 'warn', 'warn', 'warn', 'warn', 'info']);
  assert.deepEqual(statusChips(connection(), state({ type: 'ongoing', phase: 'IN_CALL' }), false).slice(1), [
    { label: 'IN_CALL', tone: 'info' }, { label: 'mic on', tone: 'info' }, { label: 'sound · earpiece', tone: 'info' }]);
});

test('the note names the other providers, and there is none for one provider', () => {
  assert.equal(alsoConnectsNote([]), null);
  assert.equal(alsoConnectsNote(['Stream']), 'Connecting also signs in to Stream, with tokens the demo makes and its default settings. To edit those instead, pick that provider first on the home screen.');
  assert.match(alsoConnectsNote(['Agora', 'Stream']) ?? '', /signs in to Agora and Stream,/);
});

test('the read-out has one value a line', () => {
  assert.equal(settingsReadout({ microphone: 'GRANTED', startOnSpeaker: false, gameSound: 'off', ringtone: null }),
    'microphone: GRANTED\nstartOnSpeaker: false\ngameSound: off\nringtone: null');
});
