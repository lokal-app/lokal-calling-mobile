import type { AudioRoute, CallMeasureJson, CallPhase, CallQualityJson, CallQualityNote, PeerStatus } from '@lokal-dev/react-native-calling';
import { gradeText, millisShort, rounded } from './LiveStats.ts';
import { providerKeyMeanings, shortValue } from './ProviderKeys.ts';

// The call in progress in words, as in the Compose demo: a log of its state changes, its facts so far, and the
// provider's own numbers so far.

/** What the call's state says at one moment. */
export type LiveMoment = { phase: CallPhase | null; peer: PeerStatus; muted: boolean; held: boolean; route: AudioRoute };

/** One line of the live call log. [atMillis] counts from when the app first saw the call. */
export type LogEntry = { atMillis: number; text: string; bad: boolean };

/** The call in progress as its state changes told it: the log, the setup times and the counts so far. */
export type LiveLog = {
  entries: LogEntry[];
  /** From the call's start here to the other phone ringing. Null for a call that came in, and until it rings. */
  timeToRingMillis: number | null;
  /** From the call's start here to its sound connecting. Null until then. */
  timeToConnectMillis: number | null;
  reconnects: number;
  /** Time spent reconnecting, with the stretch still going on. */
  reconnectMillis: number;
  mutes: number;
  holds: number;
  route: AudioRoute | null;
  routeChanges: number;
};

export const EMPTY_LOG: LiveLog = { entries: [], timeToRingMillis: null, timeToConnectMillis: null, reconnects: 0, reconnectMillis: 0, mutes: 0, holds: 0, route: null, routeChanges: 0 };
const MAX_ENTRIES = 200;

export function routeText(route: AudioRoute): string { return route.toLowerCase().replaceAll('_', ' '); }

/** Keeps a [LiveLog] from the call's state changes. The SDK gives its own timeline only with the summary, after the call. */
export class LiveCallLog {
  private before: LiveMoment | null = null;
  private startedAt = 0;
  private reconnectingSince: number | null = null;
  private reconnectedMillis = 0;
  private log: LiveLog = EMPTY_LOG;

  /** A new call starts clean. */
  reset(): LiveLog { this.before = null; this.reconnectingSince = null; this.reconnectedMillis = 0; this.log = EMPTY_LOG; return this.log; }

  /** Adds what [moment] changed at [now]. */
  add(moment: LiveMoment, now: number): LiveLog {
    const was = this.before;
    if (was === null) this.startedAt = now;
    const at = now - this.startedAt;
    const added: LogEntry[] = [];
    const say = (text: string, bad = false) => { added.push({ atMillis: at, text, bad }); };
    let next = this.log;
    if (was === null) say(moment.phase === 'INCOMING' ? 'Call came in' : 'Call started');
    if (moment.peer === 'RINGING' && was?.peer !== 'RINGING' && next.timeToRingMillis === null) { say('Their phone rings'); next = { ...next, timeToRingMillis: at }; }
    if (moment.phase !== was?.phase) {
      if (moment.phase === 'CONNECTING') say('Connecting');
      else if (moment.phase === 'IN_CALL') {
        if (next.timeToConnectMillis === null) { say('Connected'); next = { ...next, timeToConnectMillis: at }; }
        else if (was?.phase === 'RECONNECTING') say(`Connection is back after ${millisShort(now - (this.reconnectingSince ?? now))}`);
      } else if (moment.phase === 'RECONNECTING') {
        say(moment.peer === 'RECONNECTING' ? 'They are reconnecting' : 'Reconnecting', true);
        next = { ...next, reconnects: next.reconnects + 1 };
      }
    }
    const since = this.reconnectingSince;
    if (moment.phase === 'RECONNECTING' && since === null) this.reconnectingSince = now;
    if (moment.phase !== 'RECONNECTING' && since !== null) { this.reconnectedMillis += now - since; this.reconnectingSince = null; }
    if (was !== null && moment.muted !== was.muted) { say(moment.muted ? 'Muted' : 'Unmuted'); if (moment.muted) next = { ...next, mutes: next.mutes + 1 }; }
    if (was !== null && moment.held !== was.held) { say(moment.held ? 'On hold' : 'Hold ended'); if (moment.held) next = { ...next, holds: next.holds + 1 }; }
    if (was !== null && moment.peer !== was.peer && moment.peer === 'ON_HOLD') say('They put the call on hold');
    if (was?.peer === 'ON_HOLD' && moment.peer !== 'ON_HOLD' && moment.phase === 'IN_CALL') say('They took the call off hold');
    if (was !== null && moment.route !== was.route) { say(`Sound moved to ${routeText(moment.route)}`); next = { ...next, routeChanges: next.routeChanges + 1 }; }
    this.before = moment;
    this.log = { ...next, entries: [...next.entries, ...added].slice(-MAX_ENTRIES), route: moment.route,
      reconnectMillis: this.reconnectedMillis + (this.reconnectingSince === null ? 0 : now - this.reconnectingSince) };
    return this.log;
  }
}

/** One fact of the call so far, in words. [bad] marks one worth a look. */
export type LiveFact = { label: string; value: string; bad: boolean };

const BAD_LOSS_PERCENT = 10;
/** A count with its time in all, as "2 · 3.4 s in all", or "0" for none. */
export function countAndTime(count: number, millis: number): string { return count === 0 ? '0' : `${count} · ${millisShort(millis)} in all`; }
function percentText(measure: CallMeasureJson): string { return `${rounded(measure.average ?? 0)}% · worst ${rounded(measure.worst ?? 0)}%`; }

/** Bytes as "512 B", "14.2 KB" or "3.1 MB". */
export function bytesText(bytes: number): string {
  return bytes < 1_000 ? `${bytes} B` : bytes < 1_000_000 ? `${rounded(bytes / 1_000)} KB` : `${rounded(bytes / 1_000_000)} MB`;
}

/** The call so far in rows: its setup, its counts, each measure's average and worst, and its totals. */
export function liveFacts(log: LiveLog, quality: CallQualityJson | null): LiveFact[] {
  const facts: (LiveFact | null)[] = [
    log.timeToRingMillis === null ? null : { label: 'Time to ring', value: millisShort(log.timeToRingMillis), bad: false },
    log.timeToConnectMillis === null ? null : { label: 'Time to connect', value: millisShort(log.timeToConnectMillis), bad: false },
    { label: 'Reconnects', value: countAndTime(log.reconnects, log.reconnectMillis), bad: log.reconnects > 0 },
    { label: 'Mutes · holds', value: `${log.mutes} · ${log.holds}`, bad: false },
    log.route === null ? null : { label: 'Sound plays on', value: routeText(log.route) + (log.routeChanges > 0 ? ` · ${log.routeChanges} ${log.routeChanges === 1 ? 'change' : 'changes'}` : ''), bad: false },
    quality?.round_trip_millis ? { label: 'Delay', value: `${rounded(quality.round_trip_millis.average ?? 0)} ms · worst ${rounded(quality.round_trip_millis.worst ?? 0)} ms`, bad: false } : null,
    quality?.uplink_loss_percent ? { label: 'Sending loss', value: percentText(quality.uplink_loss_percent), bad: (quality.uplink_loss_percent.worst ?? 0) >= BAD_LOSS_PERCENT } : null,
    quality?.downlink_loss_percent ? { label: 'Receiving loss', value: percentText(quality.downlink_loss_percent), bad: (quality.downlink_loss_percent.worst ?? 0) >= BAD_LOSS_PERCENT } : null,
    quality && quality.send_kbps !== null && quality.receive_kbps !== null
      ? { label: 'Average bitrate', value: `${rounded(quality.send_kbps)} up · ${rounded(quality.receive_kbps)} down, kbps`, bad: false } : null,
    quality && quality.bytes_sent !== null && quality.bytes_received !== null
      ? { label: 'Data so far', value: `${bytesText(quality.bytes_sent)} up · ${bytesText(quality.bytes_received)} down`, bad: false } : null,
    quality?.worst_network_quality ? { label: 'Worst network', value: gradeText(quality.worst_network_quality), bad: quality.worst_network_quality === 'POOR' } : null,
    quality?.remote_audio_received === false ? { label: 'Their sound', value: 'none played yet', bad: true } : null,
  ];
  return facts.filter((fact): fact is LiveFact => fact !== null);
}

/** What a note about the numbers means for someone reading them. A note the demo doesn't know is shown by name. */
export function noteText(note: CallQualityNote): string {
  switch (note) {
    case 'REMOTE_TALK_BY_VOLUME': return 'Their talk time is a guess from volume, so noise counts as speech.';
    case 'SPEECH_BY_SERVER': return 'Who speaks is the server\'s word, the same on both phones.';
    case 'RECEIVE_LOSS_INCLUDES_SENDER': return 'Receiving loss includes what their phone lost on its way up.';
    default: { const words = String(note).toLowerCase().replaceAll('_', ' '); return `${words.charAt(0).toUpperCase()}${words.slice(1)}.`; }
  }
}

/** The other person's talk time, in words that say how far to trust it. */
export function theirTalkText(millis: number, notes: CallQualityNote[]): string {
  if (notes.includes('REMOTE_TALK_BY_VOLUME')) return `About ${millisShort(millis)}, by volume`;
  return notes.includes('SPEECH_BY_SERVER') ? `${millisShort(millis)}, as the server heard it` : millisShort(millis);
}

/** One of the provider's own numbers so far: its key, its value cut short, and what the guides say it means. */
export type LiveProviderNumber = { key: string; value: string; meaning: string | null };

/** The provider's own numbers so far, one row a key. */
export function liveProviderNumbers(stats: Record<string, unknown> | null): LiveProviderNumber[] {
  return Object.entries(stats ?? {}).map(([key, value]) => ({ key, value: shortValue(value), meaning: providerKeyMeanings[key] ?? null }));
}
