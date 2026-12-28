import type { CallPhase, CallQualityJson, NetworkQuality, PeerStatus } from '@lokal-dev/react-native-calling';

// The call screen's live stats, as in the Compose demo: the last minutes of a call, kept as points for the graphs.

/** The call at one moment, for the live graphs. A number is null when the provider hadn't measured it. */
export type LivePoint = {
  /** When it was read, on the history's own clock. */
  atMillis: number;
  grade: NetworkQuality | null;
  delayMillis: number | null;
  lossSending: number | null;
  lossReceiving: number | null;
  /** The bitrate now, from the change in bytes. */
  kbpsUp: number | null;
  kbpsDown: number | null;
  localSpeaking: boolean;
  remoteSpeaking: boolean;
  muted: boolean;
  held: boolean;
  reconnecting: boolean;
  /** Nothing comes from the other person: their phone dropped, or their sound doesn't reach the provider. */
  noSoundArriving: boolean;
};

/** How much of the call the graphs show. */
export const LIVE_RANGES = [{ label: '1 min', millis: 60_000 }, { label: '5 min', millis: 300_000 }, { label: '15 min', millis: 900_000 }] as const;
export type LiveRange = (typeof LIVE_RANGES)[number];

/** Below this the other person's sound isn't arriving. A silent microphone still sends about 1 kbps. */
const NO_SOUND_KBPS = 0.3;

/**
 * A bitrate from a byte count that the provider renews at its own pace: every 2 s or so on Agora, every 10 s on
 * Stream on Android. Between two renewals the last rate stands. A count that stays the same for well over the
 * provider's pace means nothing flows.
 */
export class Rate {
  private bytes: number | null = null;
  private changedAt = 0;
  /** How long the count last took to change. */
  private pace = 0;
  private kbps: number | null = null;

  reset() { this.bytes = null; this.kbps = null; this.pace = 0; }

  at(now: number | null, time: number): number | null {
    const before = this.bytes;
    if (now === null) return this.kbps;
    // The first count, or one that went down and so started afresh: nothing to compare with.
    if (before === null || now < before) { this.bytes = now; this.changedAt = time; if (before !== null) this.kbps = null; }
    else if (now > before) {
      const millis = time - this.changedAt;
      // After a stall the gap is the stall, not the provider's pace: the pace it had stands.
      if (millis > 0) { if (this.kbps !== 0 || this.pace === 0) this.pace = millis; this.kbps = (now - before) * 8 / millis; }
      this.bytes = now; this.changedAt = time;
    }
    // Before the first change the pace isn't known, so a slow provider gets its ten seconds.
    else if (time - this.changedAt > (this.pace === 0 ? 12_000 : Math.max(3_000, this.pace * 3 / 2))) this.kbps = 0;
    return this.kbps;
  }
}

/** The last minutes of a call, one point per reading. The SDK gives only the numbers so far, so a graph needs the app to keep them. */
export class LiveStatsHistory {
  private points: LivePoint[] = [];
  private readonly up = new Rate();
  private readonly down = new Rate();
  private readonly windowMillis: number;
  constructor(windowMillis: number = LIVE_RANGES[LIVE_RANGES.length - 1].millis) { this.windowMillis = windowMillis; }

  /** Adds what [quality] says at [now]. A null quality is no call: the history starts over. */
  add(quality: CallQualityJson | null, now: number, flags: { muted?: boolean; held?: boolean; reconnecting?: boolean } = {}): LivePoint[] {
    if (quality === null) { this.points = []; this.up.reset(); this.down.reset(); return this.points; }
    const held = flags.held === true;
    const kbpsDown = this.down.at(quality.bytes_received, now);
    // On hold nothing is played here, so nothing arriving is no fault.
    const nothing = kbpsDown !== null && kbpsDown < NO_SOUND_KBPS && !held;
    const point: LivePoint = {
      atMillis: now, grade: quality.network_quality, delayMillis: quality.round_trip_millis?.latest ?? null,
      lossSending: quality.uplink_loss_percent?.latest ?? null,
      // With nothing arriving there is no loss to measure: the provider's last value is stale.
      lossReceiving: nothing ? null : quality.downlink_loss_percent?.latest ?? null,
      kbpsUp: this.up.at(quality.bytes_sent, now), kbpsDown,
      localSpeaking: quality.local_speaking === true, remoteSpeaking: quality.remote_speaking === true,
      muted: flags.muted === true, held, reconnecting: flags.reconnecting === true, noSoundArriving: nothing,
    };
    this.points = [...this.points, point].filter((it) => now - it.atMillis <= this.windowMillis);
    return this.points;
  }
}

/** How long before the last point [point] was read, as "now", "22 s ago" or "3 min 5 s ago". */
export function agoText(points: LivePoint[], point: LivePoint): string {
  const seconds = Math.floor(((points[points.length - 1]?.atMillis ?? point.atMillis) - point.atMillis) / 1000);
  if (seconds <= 0) return 'now';
  return seconds < 60 ? `${seconds} s ago` : `${Math.floor(seconds / 60)} min ${seconds % 60} s ago`;
}

/** The point nearest to [fraction] of the way along the window that ends at the last point: 0 is its start, 1 is now. */
export function pointAt(points: LivePoint[], fraction: number, windowMillis: number): LivePoint | null {
  const last = points[points.length - 1];
  if (!last) return null;
  const at = last.atMillis - windowMillis + Math.min(1, Math.max(0, fraction)) * windowMillis;
  return points.reduce((best, it) => Math.abs(it.atMillis - at) < Math.abs(best.atMillis - at) ? it : best, points[0]);
}

/** What is wrong with the call's connection right now, in a few words, or null when it holds. */
export function troubleText(phase: CallPhase | null, peer: PeerStatus | null): string | null {
  if (peer === 'RECONNECTING') return 'They are reconnecting';
  return phase === 'RECONNECTING' ? 'Reconnecting' : null;
}

/** A grade in a word, and "Measuring" before the provider gave one. */
export function gradeText(grade: NetworkQuality | null | undefined): string {
  return grade === 'EXCELLENT' ? 'Excellent' : grade === 'GOOD' ? 'Good' : grade === 'POOR' ? 'Poor' : 'Measuring';
}

/** A number to one decimal place, without a trailing ".0": 1.5, 7, 0.3. */
export function rounded(value: number): string {
  const tenths = Math.round(value * 10);
  return tenths % 10 === 0 ? String(tenths / 10) : (tenths / 10).toFixed(1);
}

/** Milliseconds as "471 ms" under a second, and as "13.2 s" from there. */
export function millisShort(millis: number): string {
  const whole = Math.round(millis);
  return whole < 1000 ? `${whole} ms` : `${(Math.floor((whole + 50) / 100) / 10).toFixed(1)} s`;
}
