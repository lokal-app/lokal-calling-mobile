import type { CallQualityJson, CallMeasureJson, CallSummaryJson, CallTimelineEventData, CallTimelineEventType } from '@lokal-dev/react-native-calling';
import { countAndTime, theirTalkText } from './LiveCallLog.ts';
import { millisShort as millisText, rounded } from './LiveStats.ts';
import { providerKeyMeanings } from './ProviderKeys.ts';

// A finished call's summary as the summary page shows it, as in the Compose demo: its values in groups, each with
// what a reader needs to understand it, and its timeline.

/** How far to trust a row's value. ESTIMATE is any value to read with care: a guess, or one that holds more or less than its name says. */
export type Trust = 'MEASURED' | 'ESTIMATE' | 'NOT_MEASURED';
/** Whether a value is good news. Only for values with a clear good and bad. */
export type ValueTone = 'PLAIN' | 'GOOD' | 'FAIR' | 'BAD';

/**
 * One value of a finished call. [field] is its key in the summary's JSON. [what] says what it is. [how] says how it
 * was measured on this call, when that changes how to read it. [read] says which values are good: the demo's own
 * rough guides, not a provider's. [caution] is shown under the label of an estimate.
 */
export type SummaryRow = { label: string; value: string; field: string; what: string; how?: string | null; read?: string | null; trust: Trust; tone: ValueTone; caution: string };
export type SummarySection = { title: string; rows: SummaryRow[] };

const NOT_MEASURED = 'Not measured';
function row(label: string, value: string, field: string, what: string, more: Partial<SummaryRow> = {}): SummaryRow {
  return { label, value, field, what, trust: 'MEASURED', tone: 'PLAIN', caution: 'Estimate', ...more };
}
function capitalized(text: string): string { return text.charAt(0).toUpperCase() + text.slice(1).toLowerCase(); }
/** Seconds as "45 s" or "2 min 5 s". */
export function callLength(seconds: number): string { return seconds < 60 ? `${seconds} s` : `${Math.floor(seconds / 60)} min ${seconds % 60} s`; }
function percentText(measure: CallMeasureJson): string { return `${rounded(measure.average ?? 0)}% · worst ${rounded(measure.worst ?? 0)}%`; }
function measureTrust(value: unknown): Trust { return value === null || value === undefined ? 'NOT_MEASURED' : 'MEASURED'; }
function lossTone(percent: number | null | undefined): ValueTone { return percent == null ? 'PLAIN' : percent < 3 ? 'GOOD' : percent < 10 ? 'FAIR' : 'BAD'; }

/** The summary in the order someone reads a call: the call, its setup, the talk, the network, the interruptions. */
export function sections(summary: CallSummaryJson, providerName: string): SummarySection[] {
  const incoming = summary.direction === 'INCOMING';
  const failed = summary.error !== null;
  const setup: (SummaryRow | null)[] = [
    row('Time to ring', summary.time_to_ring_millis === null ? 'None' : millisText(summary.time_to_ring_millis), 'time_to_ring_millis',
      incoming ? 'From the ring push arriving to this phone ringing. None when no push came before the ring.'
        : 'From starting the call to the other phone ringing. None when it never rang.', { read: 'Under 2 s feels quick.' }),
    row('Rang for', summary.ring_millis === null ? 'Never rang' : millisText(summary.ring_millis), 'ring_millis', 'How long the call rang before it was answered or ended.'),
    row('Time to connect', summary.time_to_connect_millis === null ? 'Never connected' : millisText(summary.time_to_connect_millis), 'time_to_connect_millis',
      incoming ? 'From answering to both people hearing each other.' : 'From starting the call to both people hearing each other. It includes the ring.',
      { read: incoming ? 'Under 2 s feels quick.' : null }),
    incoming ? row('Woken by push', summary.from_push ? 'Yes' : 'No', 'from_push',
      "Whether the backend's push reached this phone before the call rang. No means the provider's own connection rang it first.") : null,
  ];
  return [
    { title: 'The call', rows: [
      row('Provider', providerName, 'provider', 'The provider that carried this call. The backend picks it for each call.'),
      row('User', summary.user_id ?? 'None', 'user_id', "This phone's user as the provider knows them: the ID the backend's connect data gave. "
        + "The backend takes a summary's user from here, not from who is signed in when it arrives."),
      row('Direction', capitalized(summary.direction), 'direction', 'Whether this phone made the call or was called.'),
      row('How it ended', summary.error?.code ?? summary.end_reason ?? 'No reason', failed ? 'error' : 'end_reason',
        'Why the call is over: who hung up, or what went wrong.', { tone: failed ? 'BAD' : 'PLAIN' }),
      row('Ended at step', summary.ended_in, 'ended_in', 'The step the call was in when it ended: still being set up, ringing, connecting, or in the call.'),
      row('In call', callLength(summary.duration_seconds), 'duration_seconds', 'How long the two people were connected. Zero for a call that never connected.'),
    ] },
    { title: 'Setup', rows: setup.filter((one): one is SummaryRow => one !== null) },
    { title: 'Talk', rows: talkRows(summary.quality) },
    { title: 'Network', rows: networkRows(summary.quality) },
    { title: 'Interruptions', rows: [
      row('Reconnects', countAndTime(summary.reconnect_count, summary.reconnect_millis), 'reconnect_count, reconnect_millis',
        'How many times this call lost its connection and got it back, and the time lost in all.', { read: 'None is the aim.', tone: summary.reconnect_count === 0 ? 'GOOD' : 'FAIR' }),
      row('Longest reconnect', summary.reconnect_count === 0 ? 'None' : millisText(summary.longest_reconnect_millis), 'longest_reconnect_millis',
        'The longest single wait for the connection to come back.'),
      row('Muted', countAndTime(summary.mute_count, summary.muted_millis), 'mute_count, muted_millis', "How many times this phone's user muted, and for how long in all."),
      row('On hold', countAndTime(summary.hold_count, summary.held_millis), 'hold_count, held_millis', 'How many times this phone put the call on hold, and for how long in all.'),
      row('Sound at the end', capitalized(summary.audio_route) + (summary.audio_route_changes === 0 ? '' : ` · ${summary.audio_route_changes} ${summary.audio_route_changes === 1 ? 'change' : 'changes'}`),
        'audio_route, audio_route_changes', 'Where the sound played when the call ended, and how many times it moved during the call.'),
    ] },
  ];
}

/** The talk rows, by what the quality's notes say of them. */
export function talkRows(q: CallQualityJson | null): SummaryRow[] {
  const notes = q?.notes ?? [];
  const byServer = notes.includes('SPEECH_BY_SERVER');
  const byVolume = notes.includes('REMOTE_TALK_BY_VOLUME');
  const mine = q?.local_talk_millis ?? null;
  const theirs = q?.remote_talk_millis ?? null;
  const arrived = q?.remote_audio_received ?? null;
  return [
    row('You spoke', mine === null ? NOT_MEASURED : millisText(mine), 'quality.local_talk_millis', "How long this phone's user spoke, in all. Not counted while muted or on hold.",
      { how: byServer ? "The provider's server said when you were speaking. It may count noise as speech." : mine === null ? null : "The provider detected speech in this phone's microphone.",
        trust: measureTrust(mine) }),
    row('They spoke', theirs === null ? NOT_MEASURED : theirTalkText(theirs, notes), 'quality.remote_talk_millis', 'How long the other person spoke, as heard on this phone.',
      { how: byVolume ? 'A guess. This provider gives only the other person\'s volume, so any sound above a fixed level counts, noise too. For the true number, read "You spoke" in the other phone\'s summary of this call.'
          : byServer ? "The provider's server said when they were speaking, so both phones agree. It may count noise as speech." : null,
        trust: theirs === null ? 'NOT_MEASURED' : byVolume ? 'ESTIMATE' : 'MEASURED' }),
    row('Their sound arrived', arrived === null ? NOT_MEASURED : arrived ? 'Yes' : 'No', 'quality.remote_audio_received', 'Whether any sound from the other person reached this phone.',
      { read: 'No on a connected call means this phone heard nothing.', trust: measureTrust(arrived), tone: arrived === null ? 'PLAIN' : arrived ? 'GOOD' : 'BAD' }),
  ];
}

/** The network rows, by what the quality's notes say of them. */
export function networkRows(q: CallQualityJson | null): SummaryRow[] {
  const notes = q?.notes ?? [];
  const withSender = notes.includes('RECEIVE_LOSS_INCLUDES_SENDER');
  const bytesEarly = notes.includes('BYTES_UP_TO_LAST_REPORT');
  const lossRead = 'Under 3% is fine. Over 10% you hear gaps.';
  const up = q?.uplink_loss_percent ?? null;
  const down = q?.downlink_loss_percent ?? null;
  const trip = q?.round_trip_millis ?? null;
  const worst = q?.worst_network_quality ?? null;
  const rates = q && q.send_kbps !== null && q.receive_kbps !== null ? [q.send_kbps, q.receive_kbps] : null;
  const bytes = q && q.bytes_sent !== null && q.bytes_received !== null ? [q.bytes_sent, q.bytes_received] : null;
  return [
    row('Loss sending', up ? percentText(up) : NOT_MEASURED, 'quality.uplink_loss_percent',
      "How much of the sound this phone sent was lost on the way to the provider's server. The average, then the worst moment.",
      { how: up ? 'Not sampled while this phone is muted or on hold: nothing is sent then.' : null, read: lossRead, trust: measureTrust(up), tone: lossTone(up?.average) }),
    row('Loss receiving', down ? percentText(down) : NOT_MEASURED, 'quality.downlink_loss_percent',
      'How much of the sound sent to this phone was lost on the way. The average, then the worst moment.',
      { how: withSender ? "On this provider it includes what the other phone lost on its way to the server. So a bad number here can be the other person's network, not this phone's." : null,
        read: lossRead, trust: down === null ? 'NOT_MEASURED' : withSender ? 'ESTIMATE' : 'MEASURED', tone: lossTone(down?.average), caution: 'With their network' }),
    row('Network delay', trip ? `${rounded(trip.average ?? 0)} ms · worst ${rounded(trip.worst ?? 0)} ms` : NOT_MEASURED, 'quality.round_trip_millis',
      "The delay between this phone and the provider's server, not to the other phone. The average, then the worst moment.",
      { read: 'Under 150 ms is fine. Over 300 ms people talk over each other.', trust: measureTrust(trip),
        tone: trip ? (trip.average ?? 0) < 150 ? 'GOOD' : (trip.average ?? 0) < 300 ? 'FAIR' : 'BAD' : 'PLAIN' }),
    row('Network at worst', worst ? capitalized(worst) : NOT_MEASURED, 'quality.worst_network_quality',
      "The worst grade the provider gave this phone's network during the call: Excellent, Good or Poor.",
      { trust: measureTrust(worst), tone: worst === 'EXCELLENT' ? 'GOOD' : worst === 'GOOD' ? 'FAIR' : worst === 'POOR' ? 'BAD' : 'PLAIN' }),
    row('Bitrate', rates ? `${rounded(rates[0])} kbps up · ${rounded(rates[1])} down` : NOT_MEASURED, 'quality.send_kbps, quality.receive_kbps',
      'The average size of the sound sent and received each second. A silent microphone sends very little.',
      { read: 'Near zero received means no sound came from the other person.', trust: measureTrust(rates) }),
    row('Bytes', bytes ? `${bytes[0]} up · ${bytes[1]} down` : NOT_MEASURED, 'quality.bytes_sent, quality.bytes_received',
      'The bytes of sound this phone sent and received in the whole call.',
      { how: bytesEarly ? "Too low on this call: the totals stop at the provider's last report, some seconds before the call ended. The bitrate is right." : null,
        trust: bytes === null ? 'NOT_MEASURED' : bytesEarly ? 'ESTIMATE' : 'MEASURED', caution: 'Stops early' }),
  ];
}

/** What a step of the timeline is: plain, good news, something to note, or trouble. */
export type StepKind = 'PLAIN' | 'GOOD' | 'CARE' | 'BAD';

/**
 * One dot on the summary's timeline. [at] is the time since the call started, as text. [stretch] colours the line
 * from this dot to the next: the call was muted, on hold or reconnecting then. [loss] grades the packet loss sampled
 * between this dot and the next, and is plain when nothing was sampled there.
 */
export type TimelineStep = { at: string; title: string; detail: string | null; kind: StepKind; stretch: StepKind | null; loss: ValueTone };

const closing: Partial<Record<CallTimelineEventType, CallTimelineEventType>> = { MUTED: 'UNMUTED', HELD: 'RESUMED', PEER_HELD: 'PEER_RESUMED', RECONNECTING: 'RECONNECTED',
  HIGH_LOSS: 'LOSS_NORMAL', HIGH_DELAY: 'DELAY_NORMAL', POOR_NETWORK: 'NETWORK_RECOVERED', NO_AUDIO_ARRIVING: 'AUDIO_ARRIVING' };
/** The pairs that colour the line between them. An unusual moment has its dots, not a colour. */
const colouring: Partial<Record<CallTimelineEventType, CallTimelineEventType>> = { MUTED: 'UNMUTED', HELD: 'RESUMED', RECONNECTING: 'RECONNECTED' };
/** The other phone's hold, in the demo's words. */
const peerTitles: Partial<Record<CallTimelineEventType, string>> = { PEER_HELD: 'They put the call on hold', PEER_RESUMED: 'They resumed the call' };
/** The SDK's unusual moments, in the demo's words. The ones that end a stretch are good news. */
const unusualTitles: Partial<Record<CallTimelineEventType, string>> = { HIGH_LOSS: 'High loss', LOSS_NORMAL: 'Loss back to normal', HIGH_DELAY: 'High delay',
  DELAY_NORMAL: 'Delay back to normal', POOR_NETWORK: 'Poor network', NETWORK_RECOVERED: 'Network recovered', NO_AUDIO_ARRIVING: 'No sound arriving',
  AUDIO_ARRIVING: 'Sound arriving again', SLOW_CONNECT: 'Slow to connect' };
const goodTypes: CallTimelineEventType[] = ['CONNECTED', 'RECONNECTED', 'LOSS_NORMAL', 'DELAY_NORMAL', 'NETWORK_RECOVERED', 'AUDIO_ARRIVING'];
const badTypes: CallTimelineEventType[] = ['HIGH_LOSS', 'HIGH_DELAY', 'POOR_NETWORK', 'NO_AUDIO_ARRIVING', 'SLOW_CONNECT', 'RECONNECTING'];
const careTypes: CallTimelineEventType[] = ['MUTED', 'UNMUTED', 'HELD', 'RESUMED', 'PEER_HELD', 'PEER_RESUMED'];
const LOSS_BEGAN = 'Loss began';

/** The number behind an unusual moment, in words, or null when it has none. */
function valueText(type: CallTimelineEventType, data: CallTimelineEventData | undefined): string | null {
  const value = data?.percent ?? data?.worst_percent ?? data?.millis ?? data?.worst_millis;
  if (value === undefined) return null;
  const way = data?.direction === 'UPLINK' ? ' sending' : data?.direction === 'DOWNLINK' ? ' receiving' : '';
  switch (type) {
    case 'HIGH_LOSS': return `${rounded(value)}%${way}`;
    case 'LOSS_NORMAL': return `worst ${rounded(value)}%${way}`;
    case 'HIGH_DELAY': return `${rounded(value)} ms`;
    case 'DELAY_NORMAL': return `worst ${rounded(value)} ms`;
    case 'SLOW_CONNECT': return `${millisText(value)} after the answer`;
    default: return null;
  }
}

type Mark = { at: number | null; step: TimelineStep; type?: CallTimelineEventType };
function step(at: string, title: string, detail: string | null = null, kind: StepKind = 'PLAIN'): TimelineStep { return { at, title, detail, kind, stretch: null, loss: 'PLAIN' }; }
function sampleLoss(sample: { uplink_loss_percent?: number; downlink_loss_percent?: number }): number | null {
  const both = [sample.uplink_loss_percent, sample.downlink_loss_percent].filter((value): value is number => typeof value === 'number');
  return both.length ? Math.max(...both) : null;
}

/**
 * The call's events in order, from its start to its end. Among them are where packet loss began and cleared, at 3%,
 * and its worst moment. The end's time is worked out from the connect time and the call's length, so it is to the second,
 * unless that would read earlier than the mark before it.
 */
export function timelineSteps(summary: CallSummaryJson): TimelineStep[] {
  const events = [...summary.timeline.events].sort((a, b) => a.at_millis - b.at_millis);
  const samples = [...summary.timeline.samples].sort((a, b) => a.at_millis - b.at_millis);
  const marks: Mark[] = [{ at: 0, step: step(millisText(0), summary.direction === 'INCOMING' ? 'Call arrived' : 'Call started') }];
  events.forEach((event, index) => {
    const ends = closing[event.type];
    let detail: string | null = null;
    if (ends) {
      const closed = events.slice(index + 1).find((later) => later.type === ends);
      detail = [valueText(event.type, event.data), closed ? `for ${millisText(closed.at_millis - event.at_millis)}` : 'until the call ended'].filter(Boolean).join(' · ');
    } else if (unusualTitles[event.type]) detail = valueText(event.type, event.data);
    else if (event.type === 'AUDIO_ROUTE_CHANGED') detail = event.data?.audio_route ? `to ${event.data.audio_route.toLowerCase()}` : null;
    else if (event.type === 'RINGING') detail = summary.ring_millis === null ? null : `rang for ${millisText(summary.ring_millis)}`;
    const kind: StepKind = goodTypes.includes(event.type) ? 'GOOD' : badTypes.includes(event.type) ? 'BAD' : careTypes.includes(event.type) ? 'CARE' : 'PLAIN';
    // A type from a newer SDK than this app knows is shown by its name.
    const title = unusualTitles[event.type] ?? peerTitles[event.type] ?? (event.type === 'AUDIO_ROUTE_CHANGED' ? 'Sound moved' : capitalized(event.type.replaceAll('_', ' ')));
    marks.push({ at: event.at_millis, step: step(millisText(event.at_millis), title, detail, kind), type: event.type });
  });
  // A dot where loss begins and where it clears, so the strip changes colour there and not at the nearest event.
  let lossy = false;
  for (const sample of samples) {
    const loss = sampleLoss(sample);
    if (loss === null || (loss >= 3) === lossy) continue;
    lossy = !lossy;
    marks.push({ at: sample.at_millis, step: lossy ? step(millisText(sample.at_millis), LOSS_BEGAN, `${rounded(loss)}%`, 'CARE') : step(millisText(sample.at_millis), 'Loss cleared', null, 'GOOD') });
  }
  // The worst moment gets a dot too. Where loss began at its worst, that one dot says both.
  const worst = samples.reduce<typeof samples[number] | null>((best, sample) => best === null || (sampleLoss(sample) ?? 0) > (sampleLoss(best) ?? 0) ? sample : best, null);
  const worstLoss = worst ? sampleLoss(worst) : null;
  if (worst && worstLoss !== null && worstLoss >= 3) {
    const way = (worst.uplink_loss_percent ?? 0) >= (worst.downlink_loss_percent ?? 0) ? 'sending' : 'receiving';
    const kind: StepKind = worstLoss < 10 ? 'CARE' : 'BAD';
    const began = marks.findIndex((mark) => mark.at === worst.at_millis && mark.step.title === LOSS_BEGAN);
    if (began >= 0) marks[began] = { at: worst.at_millis, step: { ...marks[began].step, detail: `${rounded(worstLoss)}% ${way}, the worst moment`, kind } };
    else marks.push({ at: worst.at_millis, step: step(millisText(worst.at_millis), `Loss rose to ${rounded(worstLoss)}%`, `${way}, the worst moment`, kind) });
  }
  const connected = events.find((event) => event.type === 'CONNECTED');
  const byLength = connected ? connected.at_millis + summary.duration_seconds * 1000 : null;
  marks.sort((a, b) => (a.at ?? Infinity) - (b.at ?? Infinity));
  // The call's length is in whole seconds, so it can end before the last mark. The end is never shown as earlier.
  const lastAt = Math.max(...marks.map((mark) => mark.at ?? 0));
  const late = byLength !== null && lastAt > byLength;
  const endAt = late ? lastAt : byLength;
  // Cut to the second, the end can read earlier than a mark in its last part of a second: 20 s after 20.3 s. It is
  // then written as the marks are, to a tenth. The "In call" row keeps the whole seconds.
  const exact = late || (endAt !== null && Math.floor(endAt / 1000) * 1000 < lastAt);
  const ended = (summary.error?.code ?? summary.end_reason)?.toLowerCase().replaceAll('_', ' ') ?? null;
  marks.push({ at: endAt, step: step(endAt === null ? '' : exact ? millisText(endAt) : callLength(Math.floor(endAt / 1000)), 'Ended', ended, summary.error ? 'BAD' : 'PLAIN') });
  const open = new Set<CallTimelineEventType>();
  return marks.map((mark, index) => {
    if (mark.type) {
      if (colouring[mark.type]) open.add(mark.type);
      else for (const [opens, closes] of Object.entries(colouring)) if (closes === mark.type) open.delete(opens as CallTimelineEventType);
    }
    const next = marks[index + 1];
    if (!next) return mark.step;
    const stretch: StepKind | null = open.has('RECONNECTING') ? 'BAD' : open.size > 0 ? 'CARE' : null;
    const from = mark.at;
    const to = next.at ?? Infinity;
    const losses = from === null ? [] : samples.filter((sample) => sample.at_millis >= from && sample.at_millis < to).map(sampleLoss).filter((loss): loss is number => loss !== null);
    return { ...mark.step, stretch, loss: lossTone(losses.length ? Math.max(...losses) : null) };
  });
}

/** How a finished call went, which picks the summary's colour. */
export type SummaryOutcome = 'ENDED' | 'NOT_CONNECTED' | 'FAILED';
/** The summary's bar: what happened, and the provider, direction and reason under it. [reason] alone is the page's pill. */
export type SummaryHead = { outcome: SummaryOutcome; title: string; subtitle: string; about: string; reason: string };

export function summaryHead(summary: CallSummaryJson, providerName: string): SummaryHead {
  const outcome: SummaryOutcome = summary.error ? 'FAILED' : summary.time_to_connect_millis !== null ? 'ENDED' : 'NOT_CONNECTED';
  const reason = summary.error?.code ?? summary.end_reason ?? 'No reason';
  const about = `${providerName} · ${capitalized(summary.direction)}`;
  return { outcome, reason, about, subtitle: `${about} · ${reason}`,
    title: outcome === 'FAILED' ? 'Call failed' : outcome === 'ENDED' ? `Call ended · ${callLength(summary.duration_seconds)}` : 'Call not connected' };
}

/** Each key of the provider's own numbers with its meaning, or with null when the guides don't list it. */
export function providerKeys(stats: Record<string, unknown> | null): [string, string | null][] {
  return Object.keys(stats ?? {}).map((key) => [key, providerKeyMeanings[key] ?? null]);
}

/** The same JSON with each fraction cut to two places, to fit a phone's width. Copy still gives the full numbers. */
export function shortNumbers(value: unknown): unknown {
  if (typeof value === 'number') return Number.isInteger(value) ? value : Math.round(value * 100) / 100;
  if (Array.isArray(value)) return value.map(shortNumbers);
  if (value !== null && typeof value === 'object') return Object.fromEntries(Object.entries(value).map(([key, one]) => [key, shortNumbers(one)]));
  return value;
}
