import type { CallStatus, CallingErrorCode } from '@lokal-dev/react-native-calling';

/** How the test app's backend picks the provider for each call. A real backend decides this; the SDK never does. */
export type CallRouting =
  /** Every call on `provider`, an SDK provider code. */
  | { type: 'only'; provider: string }
  /** An A/B split: `agoraPercent` of calls on Agora, 0 to 100, and the rest on Stream. */
  | { type: 'split'; agoraPercent: number };

/** The routing in a few words, for the timeline. */
export function routingLabel(routing: CallRouting): string {
  return routing.type === 'only' ? `${routing.provider} only` : `split: ${routing.agoraPercent}% agora, ${100 - routing.agoraPercent}% stream`;
}

/** A call the caller's phone saw finish: whether it ever connected, and how it ended. */
export type FinishedCall = { callId: string; connected: boolean; status: CallStatus };

const PROVIDERS = ['agora', 'stream'];
const REMEMBERED_CALLS = 20;
/** Failures another provider may not have. The phone's own, such as a refused microphone, aren't here. */
const PROVIDER_FAILURES: readonly CallingErrorCode[] = ['PROVIDER_FAILURE', 'PROVIDER_UNAVAILABLE', 'UNSUPPORTED_PROVIDER', 'CONNECTION_LOST', 'CREDENTIAL_FAILURE', 'TIMEOUT'];

/** Whether the call ended because its provider let it down, not because of what either person did. */
function failedOnProvider(status: CallStatus): boolean {
  if (status.type === 'failed') return PROVIDER_FAILURES.includes(status.error.code);
  // The provider couldn't reach the other phone. The other provider may.
  return status.type === 'ended' && status.reason === 'UNREACHABLE';
}

/**
 * The part of a backend that picks a call's provider, and makes the backup call when one fails. A call belongs to
 * one provider for its whole life, so a backup is a new call with a new call ID.
 */
export class CallRouter {
  routing: CallRouting = { type: 'only', provider: 'agora' };
  /** Whether a call that fails on its provider is made again, as a new call, on the other one. */
  backup = false;
  /** The latest calls this backend made, by call ID. */
  private readonly attempts = new Map<string, { provider: string; isBackup: boolean }>();
  private readonly roll: () => number;

  /** `roll` gives a number from 0 to 99 for each split call. */
  constructor(roll: () => number = () => Math.floor(Math.random() * 100)) { this.roll = roll; }

  /** The provider for a new call. */
  route(): string {
    const routing = this.routing;
    return routing.type === 'only' ? routing.provider : this.roll() < routing.agoraPercent ? 'agora' : 'stream';
  }

  /** Notes that the backend made the call `callId` on `provider`. */
  made(callId: string, provider: string, isBackup = false): void {
    this.attempts.set(callId, { provider, isBackup });
    const oldest = this.attempts.keys().next();
    if (this.attempts.size > REMEMBERED_CALLS && !oldest.done) this.attempts.delete(oldest.value);
  }

  /**
   * The provider for the backup of the call that `finished`, or null when it gets none. Only a call this backend
   * made, that failed before it connected, with backup on. A backup call gets no backup of its own.
   */
  backupFor(finished: FinishedCall): string | null {
    if (!this.backup) return null;
    const failed = this.attempts.get(finished.callId);
    if (!failed || failed.isBackup || finished.connected || !failedOnProvider(finished.status)) return null;
    return PROVIDERS.find((provider) => provider !== failed.provider) ?? null;
  }
}
