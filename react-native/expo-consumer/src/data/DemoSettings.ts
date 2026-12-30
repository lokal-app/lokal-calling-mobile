import { DEFAULT_CHANNEL } from '../providers/agora/LocalTokenSource.ts';

/** Which provider the demo calls through. Saved across restarts. */
export type BackendMode = 'agora' | 'stream';
export const BACKEND_MODES: readonly (readonly [BackendMode, string])[] = [['agora', 'Agora'], ['stream', 'Stream']];
export type TokenAnswer = 'fresh' | 'nothing' | 'invalid' | 'error';
export type CancelReason = 'cancelled' | 'answered_elsewhere' | 'no_answer' | null;
/** The backend's `call_step_mode`. */
export type StepMode = 'parallel' | 'sequential';
/** How the demo's step handler answers an accept: never answering lets the SDK's timeout fail it. */
export type StepReply = 'go' | 'stop' | 'never' | 'throw';
/** How the demo's backend answers a call summary. Throwing is an uploader that fails, which the SDK takes as try later. */
export type UploadReply = 'sent' | 'try_later' | 'give_up' | 'throw';
export const UPLOAD_REPLIES: readonly UploadReply[] = ['sent', 'try_later', 'give_up', 'throw'];
export const STEP_MODES: readonly StepMode[] = ['parallel', 'sequential'];
export const STEP_REPLIES: readonly StepReply[] = ['go', 'stop', 'never', 'throw'];
/** Seconds the step handler waits before answering. 15 s is past the SDK's 10 s default timeout. */
export const STEP_DELAYS = [0, 3, 8, 15] as const;

export type DemoSettings = {
  userId: string;
  userName: string;
  partnerId: string;
  /** The provider on screen: its form, its test data and the header's connection. The first of `providers`, when any is picked. */
  backendMode: BackendMode;
  /** The providers this phone signs in to, in the order picked. A call can use any of them. */
  providers: BackendMode[];
  /** The backend calls again on the other provider when a call fails on its own. */
  backup: boolean;
  /** The share of calls on Agora, in percent, when the backend picks each call's provider itself. */
  splitPercent: number;
  /** The providers whose tokens the backend spoils, from the next connect, call or token request. */
  badTokens: BackendMode[];
  lifetime: number;
  tokenAnswer: TokenAnswer;
  renewalLifetime: number | null;
  manualCredentials: boolean;
  appId: string;
  rtmToken: string;
  rtcToken: string;
  /** Agora's RTC channel: a typed one is every call's room. Empty, or left as it starts: a new room for each call. */
  channel: string;
  /** Stream's credentials. */
  streamApiKey: string;
  streamUserToken: string;
  pushName: boolean;
  pushPhoto: boolean;
  cancelReason: CancelReason;
  /** The app sets a call step handler. */
  stepHandler: boolean;
  stepMode: StepMode;
  stepReply: StepReply;
  stepDelaySeconds: number;
  /** The app sets a call summary uploader. */
  summaryUploader: boolean;
  uploadReply: UploadReply;
  /** The backend's `call_summary_max_samples`, which the next connect sends. */
  uploadSamples: number;
};

/** No credentials, for every provider: what a newly chosen user or provider starts with. */
export const NO_CREDENTIALS = { appId: '', rtmToken: '', rtcToken: '', streamApiKey: '', streamUserToken: '' } as const;
/** The settings the credentials screen can edit. */
export type CredentialKey = keyof typeof NO_CREDENTIALS | 'channel';

/** The shares of calls a split can give Agora, in percent. Stream gets the rest. */
export const SPLIT_PERCENTS = [10, 30, 50, 70, 90] as const;

/** The providers `setup` signs in to, the one on screen first. */
export function pickedModes(setup: Pick<DemoSettings, 'backendMode' | 'providers'>): BackendMode[] {
  return setup.providers.includes(setup.backendMode) ? [setup.backendMode, ...setup.providers.filter((mode) => mode !== setup.backendMode)] : [...setup.providers];
}

export const LIFETIMES = [3600, 300, 120, 60] as const;

/** "1 hour", "5 min": a token lifetime for the screens. */
export function lifetimeText(seconds: number): string {
  return seconds % 3600 === 0 ? `${seconds / 3600} hour${seconds === 3600 ? '' : 's'}` : `${seconds / 60} min`;
}

export function checkLifetime(seconds: number): number {
  if (!Number.isInteger(seconds) || seconds < 60 || seconds > 86_400) throw new Error('A token lasts 1–1440 whole minutes.');
  return seconds;
}

export function defaultSettings(userId: string): DemoSettings {
  return {
    userId, userName: `User ${userId}`, partnerId: '', backendMode: 'agora', providers: ['agora', 'stream'], backup: false, splitPercent: 50, badTokens: [], lifetime: 3600,
    tokenAnswer: 'fresh', renewalLifetime: null, manualCredentials: false,
    ...NO_CREDENTIALS, channel: DEFAULT_CHANNEL,
    pushName: true, pushPhoto: true, cancelReason: 'cancelled',
    stepHandler: false, stepMode: 'parallel', stepReply: 'go', stepDelaySeconds: 3,
    summaryUploader: true, uploadReply: 'sent', uploadSamples: 0,
  };
}

/** The sample limits the tester can pick: none, a few to see a call thinned, and all a call can have. */
export const SAMPLE_LIMITS = [0, 5, 60, 720];

/** The connect data's `settings`: the SDK's defaults, and what the switches chose. */
export function callingSettings(setup: Pick<DemoSettings, 'stepMode' | 'uploadSamples'>) {
  return { incoming_call_ring_timeout_millis: 30_000, call_reconnect_timeout_millis: 30_000,
    disconnect_detection_timeout_millis: 10_000, provider_connection_timeout_millis: 15_000,
    call_media_connection_timeout_millis: 20_000, credential_request_timeout_millis: 10_000,
    call_step_timeout_millis: 10_000, call_step_mode: setup.stepMode, call_summary_max_samples: setup.uploadSamples,
    android_telecom_enabled: true };
}
