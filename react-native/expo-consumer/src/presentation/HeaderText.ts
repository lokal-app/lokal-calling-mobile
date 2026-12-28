import type { CallState, ProviderConnection } from '@lokal-dev/react-native-calling';
import type { DemoRoute } from '../navigation/DemoNavigation.ts';
import type { TimelineEntry, TimelineTone } from '../timeline/DemoTimeline.ts';

/** The words of the navy header and the chips under it, as the Compose demo has them. */

export type HeaderText = { title: string; subtitle: string; /** The back control's word. */ back: string };

/**
 * The header's title and subtitle for `route`. `providers` are the picked providers' names, and `summary` is the
 * first one's own detail, such as Agora's channel. The lobby names the providers when there are two.
 */
export function headerText(route: DemoRoute, user: { id: string; name: string }, providers: readonly string[], summary: string): HeaderText {
  const who = `${user.name} · ${user.id}`;
  switch (route) {
    case 'users': return { title: 'Two phones, one call', subtitle: 'Choose this device’s user.', back: 'Back' };
    case 'credentials': return { title: who, subtitle: 'Review or edit the credentials before connecting.', back: 'Back' };
    case 'connecting': return { title: `Connecting ${user.name}`, subtitle: `Signing in to ${providers.join(' and ')}…`, back: 'Back' };
    case 'lobby': return { title: who, subtitle: providers.length > 1 ? providers.join(' + ') : `${providers[0] ?? ''} · ${summary}`, back: 'Disconnect' };
    case 'call': return { title: '', subtitle: '', back: 'Back' };
  }
}

/** The lobby header's numbers: the connection in a word, the calls seen, and the Inspector's entries. */
export function headerMetrics(connection: ProviderConnection, entries: readonly TimelineEntry[]): { value: string; label: string }[] {
  const calls = new Set(entries.filter((entry) => entry.kind === 'event' && entry.callId).map((entry) => entry.callId));
  return [
    { value: connection.state === 'CONNECTED' ? 'Online' : connection.state.toLowerCase(), label: 'connection' },
    { value: String(calls.size), label: 'calls' },
    { value: String(entries.length), label: 'entries' },
  ];
}

export type StatusChipText = { label: string; tone: TimelineTone };

/** The strip under the lobby's header: connection, call, microphone and audio route, each as a word and a tone. */
export function statusChips(connection: ProviderConnection, state: CallState, startOnSpeaker: boolean): StatusChipText[] {
  const chips: StatusChipText[] = [];
  switch (connection.state) {
    case 'CONNECTED': chips.push({ label: 'connected', tone: 'good' }); break;
    case 'CONNECTING': chips.push({ label: 'connecting', tone: 'warn' }); break;
    case 'RECONNECTING': chips.push({ label: 'reconnecting', tone: 'warn' }); break;
    default: chips.push(connection.error ? { label: `offline · ${connection.error.code}`, tone: 'bad' } : { label: 'offline', tone: 'neutral' });
  }
  const status = state.status;
  switch (status.type) {
    case 'idle': chips.push({ label: 'no call', tone: 'neutral' }); break;
    case 'ongoing': chips.push({ label: status.phase, tone: status.phase === 'RECONNECTING' ? 'warn' : 'info' }); break;
    case 'ended': chips.push({ label: `ended · ${status.reason}`, tone: 'neutral' }); break;
    case 'failed': chips.push({ label: `failed · ${status.error.code}`, tone: 'bad' }); break;
  }
  if (status.type === 'ongoing') {
    if (state.onHold) chips.push({ label: 'on hold · phone call', tone: 'warn' });
    if (state.peer === 'ON_HOLD') chips.push({ label: "they're on hold", tone: 'warn' });
    chips.push(state.microphoneMuted ? { label: 'muted', tone: 'warn' } : { label: 'mic on', tone: 'info' });
    chips.push({ label: `sound · ${state.audioRoute.toLowerCase().replaceAll('_', ' ')}`, tone: 'info' });
  } else chips.push({ label: startOnSpeaker ? 'starts on speaker' : 'starts on earpiece', tone: 'neutral' });
  return chips;
}

/** The names of the other picked providers, which connect with the first and have no form: "Stream", "A and B". */
export function alsoConnectsNote(others: readonly string[]): string | null {
  if (others.length === 0) return null;
  return `Connecting also signs in to ${others.join(' and ')}, with tokens the demo makes and its default settings. To edit those instead, pick that provider first on the home screen.`;
}

/** The State tab's read-out of permissions and settings, one `name: value` a line. */
export function settingsReadout(values: Record<string, unknown>): string {
  return Object.entries(values).map(([name, value]) => `${name}: ${String(value)}`).join('\n');
}
