import type { CallState } from '@lokal-dev/react-native-calling';

export function clock(seconds: number): string { return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`; }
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
    case 'RECONNECTING': return state?.peer === 'RECONNECTING' ? 'Their connection dropped · reconnecting…' : 'Reconnecting…';
    case 'IN_CALL': return `${clock(seconds)}${state?.onHold ? ' · Audio on hold' : state?.peer === 'ON_HOLD' ? " · Their audio is on hold" : ''}`;
  }
}
export function avatarLetter(name: string): string { return name.replace(/^User /, '').trim().charAt(0).toUpperCase() || '?'; }
export function displayJson(value: unknown): string { return typeof value === 'string' ? value : JSON.stringify(value, null, 2) ?? 'none'; }
