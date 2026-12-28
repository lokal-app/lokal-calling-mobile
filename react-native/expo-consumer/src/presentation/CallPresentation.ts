import type { CallState } from '@lokal-dev/react-native-calling';

/** mm:ss. */
export function clock(seconds: number): string { return `${String(Math.floor(seconds / 60)).padStart(2, '0')}:${String(seconds % 60).padStart(2, '0')}`; }
/** The call's one-line status. [seconds]: the call's clock, from `useCallSeconds`. */
export function callText(state: CallState | null, preparing = false, seconds = 0): string {
  if (preparing) return 'Preparing call…';
  const status = state?.status;
  if (!status || status.type === 'idle') return 'No call';
  if (status.type === 'ended') return `Ended · ${status.reason.toLowerCase().replaceAll('_', ' ')}`;
  if (status.type === 'failed') return `Failed · ${status.error.message}`;
  switch (status.phase) {
    case 'PREPARING': return 'Preparing call…';
    case 'OUTGOING': return state?.peer === 'RINGING' ? 'Ringing…' : 'Calling…';
    case 'INCOMING': return 'Incoming audio call';
    case 'CONNECTING': return 'Connecting audio…';
    case 'RECONNECTING': return `${state?.peer === 'RECONNECTING' ? 'Waiting for the other person…' : 'Reconnecting…'} · ${clock(seconds)}`;
    case 'IN_CALL': return `${clock(seconds)} · ${state?.onHold ? "on hold: you're on a phone call" : state?.peer === 'ON_HOLD' ? "on hold: they're on a phone call" : 'in call'}`;
  }
}
export function avatarLetter(name: string): string { return name.replace(/^User /, '').trim().charAt(0).toUpperCase() || '?'; }
export function displayJson(value: unknown): string { return typeof value === 'string' ? value : JSON.stringify(value, null, 2) ?? 'none'; }

type AudioDevice = CallState['audioDevices'][number];
/** A sound device as a phone names it: the earpiece is "Phone". */
export function audioDeviceLabel(device: Pick<AudioDevice, 'route' | 'name'>): string {
  return device.route === 'EARPIECE' ? 'Phone' : device.route === 'SPEAKER' ? 'Speaker'
    : device.name ?? `${device.route.charAt(0)}${device.route.slice(1).toLowerCase().replaceAll('_', ' ')}`;
}
/**
 * The call screen's sound button. [pair] is a phone with only its earpiece and speaker: the button then switches
 * between them. Any other list of two or more, such as a speaker and a wired headset, opens the list and names the
 * device that plays.
 */
export function audioToggle(devices: readonly Pick<AudioDevice, 'route' | 'name'>[], route: CallState['audioRoute']): { pair: boolean; on: boolean; label: string } {
  const pair = devices.length === 2 && devices.some((device) => device.route === 'EARPIECE') && devices.some((device) => device.route === 'SPEAKER');
  if (pair) return { pair, on: route === 'SPEAKER', label: route === 'SPEAKER' ? 'Speaker on' : 'Speaker off' };
  if (devices.length < 2) return { pair, on: false, label: devices[0] ? audioDeviceLabel(devices[0]) : 'Sound' };
  const playing = devices.find((device) => device.route === route);
  return { pair, on: route !== 'EARPIECE', label: `Audio: ${playing ? audioDeviceLabel(playing) : '…'} ▾` };
}
