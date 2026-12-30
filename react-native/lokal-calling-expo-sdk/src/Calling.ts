import { bridgeJsonText, JsObjectCache, LokalCore, type LokalSubscription } from '@lokal-dev/react-native-core';
import { NativeModule, requireNativeModule } from 'expo';

/** A provider code, such as "agora". */
export type CallingProvider = string;

/** Build details of a provider module. */
export type ProviderMetadata = {
  moduleVersion: string;
  /** The vendor SDKs the module is built on, by name, for example Agora's `rtc` and `rtm`. */
  vendorSdkVersions: Record<string, string>;
  extras: Record<string, string>;
};

export type AvailableProvider = {
  provider: CallingProvider;
  metadata: ProviderMetadata;
};

export type UnavailableProvider = {
  provider: CallingProvider;
  reasonCode: string;
  reasonMessage: string;
  metadata: ProviderMetadata;
};

/** Which providers can take a call right now: `available` are connected; `unavailable` aren't, with the reason. */
export type ProviderStatusReport = {
  callingSdkVersion: string;
  available: AvailableProvider[];
  unavailable: UnavailableProvider[];
};

export type ConfigurableProvider = {
  provider: CallingProvider;
  metadata: ProviderMetadata;
};

/** The providers this app includes that the backend's connect data can set up. Changes only with an app update. */
export type ConfigurableProviders = {
  callingSdkVersion: string;
  providers: ConfigurableProvider[];
};

/** A provider module's build details with the backend's keys. `extras` is left out when there are none. */
export type ProviderMetadataJson = {
  module_version: string;
  vendor_sdk_versions: Record<string, string>;
  extras?: Record<string, string>;
};

/** A provider status report with the backend's keys: what `providerStatusJson()` returns. */
export type ProviderStatusReportJson = {
  calling_sdk_version: string;
  available: { provider: CallingProvider; metadata: ProviderMetadataJson }[];
  unavailable: { provider: CallingProvider; reason_code: string; reason_message: string; metadata: ProviderMetadataJson }[];
};

/** The providers the app includes, with the backend's keys: what `configurableProvidersJson()` returns. */
export type ConfigurableProvidersJson = {
  calling_sdk_version: string;
  providers: { provider: CallingProvider; metadata: ProviderMetadataJson }[];
};

export type CallPhase = 'PREPARING' | 'OUTGOING' | 'INCOMING' | 'CONNECTING' | 'IN_CALL' | 'RECONNECTING';

/** Whether this phone received the call or made it. Fixed for the call's whole life. */
export type CallDirection = 'INCOMING' | 'OUTGOING';

export type CallEndReason =
  | 'LOCAL_HANGUP'
  | 'REMOTE_HANGUP'
  | 'DECLINED'
  | 'BUSY'
  | 'NO_ANSWER'
  | 'CANCELLED'
  | 'UNREACHABLE'
  | 'ANSWERED_ELSEWHERE'
  /** Your backend refused the accept: your call step handler answered 'stop'. Both phones end with it. */
  | 'REFUSED'
  /** Your backend ended the call, for example when the balance ran out. Both phones end with it. */
  | 'ENDED_BY_SERVER'
  | 'DISPOSED'
  | 'UNKNOWN';

/** Where a call's sound plays. */
export type AudioRoute = 'EARPIECE' | 'SPEAKER' | 'WIRED_HEADSET' | 'BLUETOOTH' | 'USB' | 'OTHER';

/** One place a call's sound can play. `name` is the device's own, such as "OnePlus Buds 3"; null for the earpiece and speaker. */
export type AudioDevice = { route: AudioRoute; name: string | null };

/** What a call carries, by the backend's code: audio, the only type this SDK makes. */
export type CallType = 'audio';

export type CallStatus =
  | { type: 'idle' }
  | { type: 'ongoing'; phase: CallPhase }
  | { type: 'ended'; reason: CallEndReason }
  | { type: 'failed'; error: CallingError };

/**
 * What the other phone is doing, one at a time. RINGING: it rings a call this phone made. RECONNECTING: while the
 * phase is RECONNECTING, it lost its connection and the call waits for it; it wins over ON_HOLD. ON_HOLD: it put its
 * audio on hold for a phone call or microphone interruption.
 */
export type PeerStatus = 'NONE' | 'RINGING' | 'RECONNECTING' | 'ON_HOLD';

/** Everything about a call right now. Settings keep their last value after the call ends. */
export type CallState = {
  status: CallStatus;
  microphoneMuted: boolean;
  /** Where the sound plays, or will play once the audio starts. */
  audioRoute: AudioRoute;
  /** Where the sound can play now. Pass a route to `audio.select`. */
  audioDevices: AudioDevice[];
  /**
   * When the call first reached IN_CALL, in epoch milliseconds; null until then. A reconnect doesn't change it. Run
   * your own timer from it for the call's clock: the state doesn't change every second.
   */
  connectedAtMillis: number | null;
  /** What the other phone is doing, when it says. */
  peer: PeerStatus;
  /** Audio held for a phone call or microphone interruption. */
  onHold: boolean;
  /** Native incoming-call UI is presenting this call. Hide the app's ringing screen while true. */
  systemIncomingCallVisible: boolean;
};

/** Who is calling, as the backend wants it shown. Empty for a call this phone made. */
export type Caller = { name: string | null; imageUrl: string | null };

/** A call's identity and data. `metadata` is what the caller attached: unverified, a hint for the ringing screen. */
export type CallContext = {
  callId: string;
  call: { provider: CallingProvider; providerData: Record<string, unknown> };
  /** Whether this phone received the call or made it. A screen opened mid-call reads it once the phase has moved on. */
  direction: CallDirection;
  metadata: Record<string, unknown> | null;
  callType: CallType;
};

/** The SDK's call events, in order. `handle` is the same object for the whole call. */
export type CallingEvent =
  | { type: 'incoming_call'; handle: CallHandle; caller: Caller }
  | { type: 'outgoing_call'; handle: CallHandle }
  | { type: 'call_connected'; handle: CallHandle }
  | { type: 'call_ended'; handle: CallHandle; reason: CallEndReason; durationSeconds: number }
  | { type: 'call_failed'; handle: CallHandle; error: CallingError; durationSeconds: number };

export type CallingErrorCode =
  | 'INVALID_CONFIGURATION'
  | 'UNSUPPORTED_PROVIDER'
  | 'PROVIDER_UNAVAILABLE'
  | 'PERMISSION_REQUIRED'
  | 'PROVIDER_BUSY'
  | 'PROVIDER_FAILURE'
  | 'CONNECTION_LOST'
  | 'SIGNED_IN_ELSEWHERE'
  | 'CREDENTIAL_FAILURE'
  | 'TIMEOUT'
  | 'DISPOSED'
  | 'INVALID_STATE';

/** A failure. `providerCode` keeps the provider's own reason, such as Agora's error number. */
export type CallingError = {
  code: CallingErrorCode;
  message: string;
  providerCode: string | null;
};

/** What `connect` did to one provider. `after_call`: it has a call in progress, and its change applies when the call ends. */
export type ProviderOutcome =
  | { type: 'online' }
  | { type: 'offline' }
  | { type: 'after_call' }
  | { type: 'failed'; error: CallingError };

/**
 * What `connect` did. `no_data`: the connect request provider gave no usable data, and nothing changed. `applied`:
 * one outcome for each provider the data lists, and each connected one it no longer lists. `unknownProviders` are
 * codes this SDK doesn't know; they were skipped.
 */
export type ConnectResult =
  | { type: 'no_data'; error: CallingError }
  | { type: 'applied'; providers: Record<CallingProvider, ProviderOutcome>; unknownProviders: string[] };

/** `accepted` acknowledges a command; state and events report its outcome. */
export type CommandResult = { type: 'accepted' } | { type: 'rejected'; error: CallingError };

export type ConnectionState = 'DISCONNECTED' | 'CONNECTING' | 'CONNECTED' | 'RECONNECTING' | 'CLOSED';

/**
 * Whether a provider can receive calls right now. `error` says why it dropped or failed, only while not connected.
 * CREDENTIAL_FAILURE means the login token was wrong or expired: connect again with fresh data.
 */
export type ProviderConnection = {
  state: ConnectionState;
  error: CallingError | null;
};

/** A provider asking for fresh credentials. Send both fields to the backend as they are. */
export type CredentialRequest = {
  provider: CallingProvider;
  data: Record<string, unknown>;
};

/** Optional connect configuration. Omitted fields use the native SDK defaults; timeouts are whole positive milliseconds. */
export type CallingSettings = {
  /** Default 30000; maximum 60000. */
  incoming_call_ring_timeout_millis?: number;
  /** Overall recovery window, including peer disconnect detection. Default 30000. */
  call_reconnect_timeout_millis?: number;
  /** Requested peer-silence detection interval. Applies to the next call; provider timing may vary. Default 10000. */
  disconnect_detection_timeout_millis?: number;
  /** Provider sign-in deadline. Default 15000. */
  provider_connection_timeout_millis?: number;
  /** Audio connection deadline after acceptance. Default 20000. */
  call_media_connection_timeout_millis?: number;
  /** Credential fetch or renewal deadline. Default 10000. */
  credential_request_timeout_millis?: number;
  /** How long the call step handler may take to answer an accept; with no answer by then, the call fails. Default 10000. */
  call_step_timeout_millis?: number;
  /**
   * When an accepted call is answered: 'parallel' (the default) answers at once and asks the call step handler at the
   * same time; 'sequential' answers only after the handler says 'go'. See `CallStep`.
   */
  call_step_mode?: CallStepMode;
  /**
   * The most `timeline.samples` a call's summary keeps when the SDK stores it for the call summary uploader. A call
   * with more is thinned evenly. Default 0, which keeps none: a call measures up to 720, about 165 KB.
   */
  call_summary_max_samples?: number;
  /**
   * Whether calls are registered with Android's Telecom, on Android 8 and newer. Default true. With false, calls work
   * as they did before Telecom. iOS ignores it.
   */
  android_telecom_enabled?: boolean;
};

/** The backend's `call_step_mode`: whether an accept waits for the call step handler. */
export type CallStepMode = 'parallel' | 'sequential';

/** Backend connect JSON. Provider-specific data stays opaque to the RN bridge. */
/**
 * The app's own choices for calls, saved on the phone, so a call that wakes a closed app uses them too. Read them from
 * `LokalCalling.options` and change them with `LokalCalling.configure`. The defaults are the SDK's.
 * - `startOnSpeaker` (false): calls start on the speaker instead of the earpiece. Applies to calls that start after it.
 * - `foregroundRingingEnabled` (true): the SDK rings for incoming calls while the app is open; on iOS, through CallKit's
 *   own screen. Background ringing is unchanged, and VoIP pushes still go to CallKit when it's false.
 * - `ringtone` (null, the phone's own): on Android a sound URI, such as `android.resource://<package>/raw/<name>` or a
 *   `content://` URI from the ringtone picker; on iOS a sound file in the app's bundle, such as `ring.caf` (`.caf`,
 *   `.aiff` or `.wav`, under 30 s). Blank counts as null. A sound that can't play falls back to the phone's, and is reported.
 * - `endCallWhenAppClosed` (false): closing the app hangs up the call the user placed or answered. On Android, removing
 *   the app from Recents otherwise leaves the call running; on iOS, swiping it away ends it anyway, and this hangs up first.
 * - `showHangUpInNotification` (true): Android's call in progress notification has a Hang up button. False: a plain
 *   notification with the caller and the time; tapping it still opens the call. Applies from the next call. No effect on iOS.
 * - `callKitIconName` (null): iOS, an image in the app's bundle or asset catalog that CallKit's screen shows as the
 *   button that opens the app: a single-color template, 40 by 40 points. One that isn't there shows none, reported.
 * - `showCallsInRecents` (false): iOS, calls appear in the Phone app's Recents. Tapping one opens the app with a
 *   start-call user activity, which the SDK doesn't handle. No effect on Android.
 */
export type CallingOptions = {
  startOnSpeaker: boolean;
  foregroundRingingEnabled: boolean;
  ringtone: string | null;
  endCallWhenAppClosed: boolean;
  showHangUpInNotification: boolean;
  callKitIconName: string | null;
  showCallsInRecents: boolean;
};

export type CallingConnectData = Record<string, unknown> & { settings?: CallingSettings };

/**
 * Gives the SDK your backend's latest connect data, as the parsed JSON object. Return null if there's none, for
 * example when the user is logged out. Throw if your backend failed: the SDK tries again later. Send the backend
 * `LokalCalling.configurableProvidersJson()`, which is `providers` with the backend's keys.
 */
export type ConnectRequestProvider = (providers: ConfigurableProviders) => Promise<CallingConnectData | null>;

/** Fetches credentials from your backend: return its provider-specific JSON object. Throwing tells the provider credentials are unavailable. */
export type CredentialProvider = (request: CredentialRequest) => Promise<Record<string, unknown>>;

/**
 * A step of a call that your call step handler hears about.
 * - `ACCEPT`: the user accepted the call. Tell your backend and answer: 'go' lets the call go on; 'stop' ends it as
 *   REFUSED on both phones. With the backend's `call_step_mode` 'parallel' (the default), the SDK answers and joins the
 *   audio at once, without waiting; with 'sequential', it answers only after 'go', and shows CONNECTING meanwhile.
 * - `NOT_CONNECTED`: a call whose accept got 'go' ended before both phones had audio. Tell your backend, so it can
 *   close the call. The answer is ignored: the call has already ended.
 */
export type CallStep = {
  kind: 'ACCEPT' | 'NOT_CONNECTED';
  call: CallContext;
  /** NOT_CONNECTED only: why the call ended, when it ended rather than failed. */
  reason: CallEndReason | null;
  /** NOT_CONNECTED only: why the call failed, when it failed. */
  error: CallingError | null;
};

export type StepAnswer = 'go' | 'stop';

/** What became of a summary given to a `CallSummaryUploader`. */
export type CallSummaryUpload =
  /** Your backend has it. The SDK forgets it. */
  | 'sent'
  /** It didn't get through this time, as with no network or a server error. The SDK keeps it and asks again later. */
  | 'try_later'
  /** Your backend refused it for good, so no later try would work. The SDK forgets it. */
  | 'give_up';

/**
 * Sends a finished call's summary to your backend and says what happened: see `setCallSummaryUploader`. Up to ten
 * run at once. Throwing, or no answer within thirty seconds, counts as 'try_later'. A call that got no answer isn't
 * stopped and no longer counts toward the ten, so give your request its own timeout, under thirty seconds.
 *
 * The same summary can come twice, as when the app stops right after sending it: your backend keeps one per call and
 * user. It takes the user from the summary's `user_id`, not from who is signed in now.
 */
export type CallSummaryUploader = (summary: CallSummaryJson) => Promise<CallSummaryUpload>;

/**
 * Checks a call's steps with your backend: see `CallStep`. Throwing, or no answer within the backend's
 * `call_step_timeout_millis` (10 s by default), fails an accepted call.
 */
export type CallStepHandler = (step: CallStep) => Promise<StepAnswer>;

/** A message your backend sent the app over a provider's connection: `body` is its `app` part, passed on unread. */
export type BackendMessage = { provider: CallingProvider; body: Record<string, unknown> };

/** A network grade, as the provider gives it. */
export type NetworkQuality = 'POOR' | 'GOOD' | 'EXCELLENT';

/** One number over a call: its average, its worst value and its latest. */
export type CallMeasureJson = { average: number | null; worst: number | null; latest: number | null };

/**
 * How a number was measured, where that matters. `REMOTE_TALK_BY_VOLUME`: the other person's talk time is a guess
 * from their volume. `SPEECH_BY_SERVER`: the provider's server says who speaks. `RECEIVE_LOSS_INCLUDES_SENDER`: the
 * receiving loss includes the other phone's sending loss. `BYTES_UP_TO_LAST_REPORT`: the byte counts stop at the
 * provider's last report.
 */
export type CallQualityNote =
  | 'REMOTE_TALK_BY_VOLUME'
  | 'SPEECH_BY_SERVER'
  | 'RECEIVE_LOSS_INCLUDES_SENDER'
  | 'BYTES_UP_TO_LAST_REPORT';

/**
 * How a call sounded and how its network held, as its provider measured it on this phone. The Kotlin SDK writes it,
 * as `CallQuality.toJson()`, so the keys are the same on Android, iOS and React Native. A value is null when the
 * provider couldn't measure it. `network_quality`, `local_speaking` and `remote_speaking` say how things are now,
 * so they matter during the call. A summary's quality leaves the two speaking keys out.
 */
export type CallQualityJson = {
  local_talk_millis: number | null;
  remote_talk_millis: number | null;
  remote_audio_received: boolean | null;
  uplink_loss_percent: CallMeasureJson | null;
  downlink_loss_percent: CallMeasureJson | null;
  round_trip_millis: CallMeasureJson | null;
  send_kbps: number | null;
  receive_kbps: number | null;
  bytes_sent: number | null;
  bytes_received: number | null;
  worst_network_quality: NetworkQuality | null;
  network_quality: NetworkQuality | null;
  local_speaking?: boolean | null;
  remote_speaking?: boolean | null;
  notes: CallQualityNote[];
};

export type CallTimelineEventType =
  | 'RINGING'
  | 'ANSWERED'
  | 'CONNECTED'
  | 'MUTED'
  | 'UNMUTED'
  | 'HELD'
  | 'RESUMED'
  | 'PEER_HELD'
  | 'PEER_RESUMED'
  | 'RECONNECTING'
  | 'RECONNECTED'
  | 'AUDIO_ROUTE_CHANGED'
  | 'HIGH_LOSS'
  | 'LOSS_NORMAL'
  | 'HIGH_DELAY'
  | 'DELAY_NORMAL'
  | 'POOR_NETWORK'
  | 'NETWORK_RECOVERED'
  | 'NO_AUDIO_ARRIVING'
  | 'AUDIO_ARRIVING'
  | 'SLOW_CONNECT';

/** Something that happened in a call, `at_millis` after it started. `audio_route` is set for a route change. */
export type CallTimelineEventJson = {
  at_millis: number;
  type: CallTimelineEventType;
  /** What this type of event carries. Left out for a type that carries nothing. */
  data?: CallTimelineEventData;
};

/**
 * What an event carries beyond its time and type. The keys depend on the type:
 * - AUDIO_ROUTE_CHANGED: `audio_route`, where the sound moved to.
 * - HIGH_LOSS: `percent`, the loss that started it, and `direction`.
 * - LOSS_NORMAL: `worst_percent`, the worst loss of the stretch that ended, and `direction`.
 * - HIGH_DELAY: `millis`, the delay that started it. DELAY_NORMAL: `worst_millis`, the worst of the stretch.
 * - SLOW_CONNECT: `millis`, the time from the answer to the connection.
 */
export type CallTimelineEventData = {
  audio_route?: AudioRoute;
  percent?: number;
  worst_percent?: number;
  millis?: number;
  worst_millis?: number;
  /** Which way the loss was. */
  direction?: CallLossDirection;
};

/** Which way packets were lost, as this phone saw it: in the sound it sent (UPLINK) or received (DOWNLINK). */
export type CallLossDirection = 'UPLINK' | 'DOWNLINK';

/** The call's numbers at one moment, `at_millis` after it started. A number that wasn't measured then is left out. */
export type CallSampleJson = {
  at_millis: number;
  network_quality?: NetworkQuality;
  round_trip_millis?: number;
  uplink_loss_percent?: number;
  downlink_loss_percent?: number;
  send_kbps?: number;
  receive_kbps?: number;
  local_speaking?: boolean;
  remote_speaking?: boolean;
};

/**
 * A call over time: its events, and a sample of its numbers every `sample_interval_millis`. `samples_included` is
 * false when the samples were left out of this copy, as in a summary given to the call summary uploader while the
 * backend's `call_summary_max_samples` is 0: `samples` is then empty though the call may have measured.
 */
export type CallTimelineJson = { events: CallTimelineEventJson[]; samples: CallSampleJson[]; sample_interval_millis: number; samples_included: boolean };

/**
 * One finished call, for your analytics: which call, how long each step took, how it ended, how it sounded
 * (`quality`), the provider's own numbers (`provider_stats`, whose keys differ by provider) and the call over time
 * (`timeline`). The Kotlin SDK writes it, as `CallSummary.toJson()`, so it is the same on Android, iOS and React
 * Native, and can go to your backend as it is. A value the call did not measure is null; a sample leaves it out
 * instead, and an event keeps what it carries in `data`. Numbers with a fraction are rounded to two decimals.
 */
export type CallSummaryJson = {
  /** The shape of this JSON. It goes up when a key is removed or changes its meaning, not when one is added. */
  schema_version: number;
  /** The Calling SDK's version that wrote it. */
  sdk_version: string;
  platform: 'android' | 'ios';
  call_id: string;
  provider: CallingProvider;
  /** This phone's user in the call: their ID with the provider, as text. Null when the provider didn't say. */
  user_id: string | null;
  direction: CallDirection;
  connected: boolean;
  duration_seconds: number;
  time_to_ring_millis: number | null;
  time_to_connect_millis: number | null;
  ring_millis: number | null;
  end_reason: CallEndReason | null;
  ended_in: CallPhase;
  error: { code: CallingErrorCode; message: string; provider_code: string | null } | null;
  reconnect_count: number;
  reconnect_millis: number;
  longest_reconnect_millis: number;
  mute_count: number;
  muted_millis: number;
  hold_count: number;
  held_millis: number;
  audio_route: AudioRoute;
  audio_route_changes: number;
  from_push: boolean;
  started_at_epoch_millis: number;
  ended_at_epoch_millis: number;
  quality: CallQualityJson | null;
  provider_stats: Record<string, unknown> | null;
  timeline: CallTimelineJson;
};

type ConnectionsChangeEvent = { connections: Record<CallingProvider, ProviderConnection> };
type CallHandleData = { id: string; context: CallContext; state: CallState; caller: Caller };
// Native sends each event's own fields, and null for the others.
type NativeCallingEvent =
  | { type: 'incoming_call'; handle: CallHandleData; caller: Caller }
  | { type: 'outgoing_call' | 'call_connected'; handle: CallHandleData }
  | { type: 'call_ended'; handle: CallHandleData; reason: CallEndReason; durationSeconds: number }
  | { type: 'call_failed'; handle: CallHandleData; error: CallingError; durationSeconds: number };

type CallingEvents = {
  onConnectionsChange(event: ConnectionsChangeEvent): void;
  onCallingEvent(event: NativeCallingEvent): void;
  onCurrentCallChange(event: { call: CallHandleData | null }): void;
  onOpenedForCall(event: { call: CallHandleData }): void;
  onCallStateChange(event: { handle: string; state: CallState }): void;
  onCallerChange(event: { handle: string; caller: Caller }): void;
  onCallReleased(event: { handle: string }): void;
  onBackendMessage(event: BackendMessage): void;
  onCallSummary(event: { json: string }): void;
  onLiveCallQualityChange(event: { json: string | null }): void;
  onLiveProviderStatsChange(event: { json: string | null }): void;
};

declare class LokalCallingModule extends NativeModule<CallingEvents> {
  sdkVersion(): string;
  providerStatus(): ProviderStatusReport;
  configurableProviders(): ConfigurableProviders;
  providerStatusJson(): string;
  configurableProvidersJson(): string;
  canRingInBackground(): boolean;
  options(): CallingOptions;
  configure(changes: Partial<CallingOptions>): void;
  connect(forceFetchConfig: boolean): Promise<ConnectResult>;
  disconnect(provider: CallingProvider): Promise<CommandResult>;
  shutdown(): void;
  handlePush(data: Record<string, string>): boolean;
  connections(): Record<CallingProvider, ProviderConnection>;
  /** [callDataJson] is the call data as JSON text (Core's `bridgeJsonText`). */
  call(callDataJson: string): CallHandleData;
  currentCall(): CallHandleData | null;
  accept(handle: string): Promise<CommandResult>;
  reject(handle: string): Promise<CommandResult>;
  hangup(handle: string): Promise<CommandResult>;
  setMuted(handle: string, muted: boolean): Promise<CommandResult>;
  toggleMute(handle: string): Promise<CommandResult>;
  selectAudioRoute(handle: string, route: AudioRoute): Promise<CommandResult>;
  /** The call in progress's numbers as the SDK's JSON text. Null with no call, or before the first numbers. */
  liveCallQuality(): string | null;
  /** The provider's own numbers of the call in progress, as JSON text. Null with no call, or before the first numbers. */
  liveProviderStats(): string | null;
}

// An app built without the package's native module fails here, saying how that happens.
function loadNativeModule(): LokalCallingModule {
  try {
    return requireNativeModule<LokalCallingModule>('LokalCalling');
  } catch (error) {
    throw new Error(
      "@lokal-dev/react-native-calling: its native module LokalCalling isn't in this build of the app. "
        + 'The package has native code, so it needs a build of the app made after it was installed '
        + "(npx expo prebuild, then a native build), and can't run in Expo Go. "
        + 'On iOS, check that pod install lists LokalReactNativeCalling. '
        + `(${error instanceof Error ? error.message : String(error)})`,
    );
  }
}

const callingModule = loadNativeModule();

// The app's functions, answered through Core. The native side asks the same keys (JsProviders).
const CONNECT_REQUEST_QUESTION = 'calling.connectRequest';
const CREDENTIALS_QUESTION = 'calling.credentials';
const CALL_STEP_QUESTION = 'calling.callStep';
const CALL_SUMMARY_UPLOAD_QUESTION = 'calling.callSummaryUpload';

// One JS object per call, by native's handle ID, while native holds the handle.
const callHandles = new JsObjectCache<CallHandle>();
// Calls native released. A payload for one can still come after its release: a reply such as call()'s for a call JS
// never saw, or an event sent just as the call was let go. JS gets an object for it but doesn't keep it, as the call
// has ended and no second release comes. The newest few are enough.
const released = new Set<string>();
const MAX_RELEASED = 20;

/**
 * One call, made or received. The app controls the call only through this. `state()` and `caller()` give the latest
 * values native sent; listeners hear every change.
 */
export class CallHandle {
  readonly context: CallContext;
  /** Microphone commands. The setting is `state().microphoneMuted`. */
  readonly microphone: { setMuted(muted: boolean): Promise<CommandResult>; toggle(): Promise<CommandResult> };
  /** Where the sound plays: one of `state().audioDevices`. */
  readonly audio: { select(route: AudioRoute): Promise<CommandResult> };
  private latestState: CallState;
  private latestCaller: Caller;
  private readonly stateListeners = new Set<(state: CallState) => void>();
  private readonly callerListeners = new Set<(caller: Caller) => void>();

  private constructor(private readonly id: string, data: CallHandleData) {
    this.context = data.context;
    this.latestState = data.state;
    this.latestCaller = data.caller;
    this.microphone = {
      setMuted: (muted) => callingModule.setMuted(id, muted),
      toggle: () => callingModule.toggleMute(id),
    };
    this.audio = { select: (route) => callingModule.selectAudioRoute(id, route) };
  }

  /** Your backend's ID for this call, the same on both phones. */
  get callId(): string {
    return this.context.callId;
  }

  state(): CallState {
    return this.latestState;
  }

  /** Who is calling, for an incoming call's ringing screen. It can change while the call rings. */
  caller(): Caller {
    return this.latestCaller;
  }

  addStateListener(listener: (state: CallState) => void): LokalSubscription {
    this.stateListeners.add(listener);
    return { remove: () => this.stateListeners.delete(listener) };
  }

  addCallerListener(listener: (caller: Caller) => void): LokalSubscription {
    this.callerListeners.add(listener);
    return { remove: () => this.callerListeners.delete(listener) };
  }

  accept(): Promise<CommandResult> {
    return callingModule.accept(this.id);
  }

  reject(): Promise<CommandResult> {
    return callingModule.reject(this.id);
  }

  /** Ends the call. On an incoming call that is still ringing, this declines it. */
  hangup(): Promise<CommandResult> {
    return callingModule.hangup(this.id);
  }

  /** @internal The object for native's handle: the one JS already has, else a new one. */
  static from(data: CallHandleData): CallHandle {
    if (released.has(data.id)) return new CallHandle(data.id, data);
    return callHandles.getOrCreate(data.id, () => new CallHandle(data.id, data));
  }

  /** @internal Keeps every handle's state and caller current. Called once, below. */
  static listenToNative(): void {
    callingModule.addListener('onCallStateChange', ({ handle, state }) => {
      const call = callHandles.get(handle);
      if (!call) return;
      call.latestState = state;
      call.stateListeners.forEach((listener) => listener(state));
    });
    callingModule.addListener('onCallerChange', ({ handle, caller }) => {
      const call = callHandles.get(handle);
      if (!call) return;
      call.latestCaller = caller;
      call.callerListeners.forEach((listener) => listener(caller));
    });
    callingModule.addListener('onCallReleased', ({ handle }) => {
      if (callHandles.get(handle)) callHandles.release(handle);
      released.add(handle);
      const oldest = released.values().next().value;
      if (released.size > MAX_RELEASED && oldest !== undefined) released.delete(oldest);
    });
  }
}

CallHandle.listenToNative();

/**
 * A call's numbers from their JSON text. Text that isn't JSON gives null, with a warning: numbers about a call
 * must never break the call or the app.
 */
function callNumbers<T = any>(json: string | null): T | null {
  if (json === null) return null;
  try {
    return JSON.parse(json) as T;
  } catch (error) {
    console.warn(`[LokalCalling] Call numbers left out, not JSON: ${String(error)}`);
    return null;
  }
}

function toCallingEvent(event: NativeCallingEvent): CallingEvent {
  const handle = CallHandle.from(event.handle);
  switch (event.type) {
    case 'incoming_call':
      return { type: event.type, handle, caller: event.caller };
    case 'outgoing_call':
    case 'call_connected':
      return { type: event.type, handle };
    case 'call_ended':
      return { type: event.type, handle, reason: event.reason, durationSeconds: event.durationSeconds };
    case 'call_failed':
      return { type: event.type, handle, error: event.error, durationSeconds: event.durationSeconds };
  }
}

/** The Lokal Calling SDK, for React Native. */
export const LokalCalling = {
  /** The Calling SDK version this app includes, such as "0.30.0". */
  sdkVersion(): string {
    return callingModule.sdkVersion();
  },

  /** Which providers can take a call right now. To send it to your backend, use `providerStatusJson()`. */
  providerStatus(): ProviderStatusReport {
    return callingModule.providerStatus();
  },

  /** The providers the backend's connect data can set up. To send it to your backend, use `configurableProvidersJson()`. */
  configurableProviders(): ConfigurableProviders {
    return callingModule.configurableProviders();
  },

  /**
   * `providerStatus()` with the backend's keys: send it to your backend when starting a call. The Kotlin SDK makes
   * it, as its `toJson()`, so it is the same on Android, iOS and React Native.
   */
  providerStatusJson(): ProviderStatusReportJson {
    return JSON.parse(callingModule.providerStatusJson());
  },

  /**
   * `configurableProviders()` with the backend's keys: send it when asking for connect data, and with the push
   * token. Made by the Kotlin SDK, as `providerStatusJson()` is.
   */
  configurableProvidersJson(): ConfigurableProvidersJson {
    return JSON.parse(callingModule.configurableProvidersJson());
  },

  /**
   * Whether a call can ring while none of the app's screens is visible. On Android it needs notifications allowed
   * and the SDK's "Incoming calls" channel on; the SDK doesn't ask: ask with `LokalCore.requestPermission('NOTIFICATIONS')`.
   * Always true on iOS. The microphone and full screen are Core's permissions too.
   */
  get canRingInBackground(): boolean {
    return callingModule.canRingInBackground();
  },

  /** The app's options now: the saved ones, else the defaults. See `CallingOptions`. */
  get options(): CallingOptions {
    return callingModule.options();
  },

  /**
   * Changes the app's options and saves them on the phone. Only the keys you pass change: `configure({ ringtone })`
   * keeps the rest, and `configure({ ringtone: null })` goes back to the phone's ringtone. Set them at the top level of
   * `index.ts`, and again when the user changes one.
   */
  configure(changes: Partial<CallingOptions>): void {
    // A key set to undefined counts as left out, as it does in JS; only null means the phone's ringtone.
    callingModule.configure(Object.fromEntries(Object.entries(changes).filter(([, value]) => value !== undefined)));
  },

  /**
   * Where the SDK gets your backend's latest connect data: for `connect`, and when a connection drops for good (the
   * SDK then connects by itself, until the app disconnects it). Fetch fresh data each time. Set it when JS starts,
   * with `setCredentialProvider`. Pass null to remove it. Until JS sets one, the SDK's own requests wait up to 30 s.
   * Removing or replacing it drops a connect still waiting for its answer, which then returns `INVALID_STATE`.
   */
  setConnectRequestProvider(provider: ConnectRequestProvider | null): void {
    LokalCore.answerQuestions<{ providers: ConfigurableProviders }>(
      CONNECT_REQUEST_QUESTION,
      provider && (({ providers }) => provider(providers)),
    );
  },

  /** Called whenever a provider needs fresh credentials. Pass null to remove it. */
  setCredentialProvider(provider: CredentialProvider | null): void {
    LokalCore.answerQuestions<CredentialRequest>(CREDENTIALS_QUESTION, provider);
  },

  /**
   * Checks a call's steps with your backend, such as the accept: see `CallStep`. Set it at the top level of
   * `index.ts`, with the providers: a call can be accepted from its notification before any screen opens. The phone
   * remembers that the app has one, so after a restart the SDK waits for JS to set it again before checking. Null,
   * the default: no check, and an accept goes on as usual. Pass null to remove it.
   */
  setCallStepHandler(handler: CallStepHandler | null): void {
    LokalCore.answerQuestions<CallStep>(CALL_STEP_QUESTION, handler && (async (step) => ({ answer: await handler(step) })));
  },

  /**
   * Calls the listener with each message your backend sends the app over a provider's connection, such as "game
   * switched". They come only while the provider is connected. Those that come before your app listens, as when a push
   * started it, are kept for your first listener, the newest 20, and are gone once it has them: so listen at the top level of
   * `index.ts`.
   */
  addBackendMessageListener(listener: (message: BackendMessage) => void): LokalSubscription {
    return callingModule.addListener('onBackendMessage', listener);
  },

  /**
   * Calls the listener with one summary per finished call, after the call's last event: send it to your analytics.
   * A summary isn't kept for a later listener, so listen at the top level of `index.ts`.
   */
  addCallSummaryListener(listener: (summary: CallSummaryJson) => void): LokalSubscription {
    return callingModule.addListener('onCallSummary', (event) => {
      const summary = callNumbers<CallSummaryJson>(event.json);
      if (summary !== null) listener(summary);
    });
  },

  /**
   * Sends each finished call's summary to your backend through `uploader`, and keeps a summary until it is sent: see
   * `CallSummaryUploader`. Set it at the top level of `index.ts`. Stored summaries are handed over when it is set,
   * after each call and after `connect()`, oldest first and up to ten at once.
   *
   * A summary is dropped, and reported as a non-fatal, when it has waited seven days or been tried fifteen times, and
   * the oldest go when more than fifty wait. At a logout, which is `disconnect` of the only provider the user is on,
   * or `shutdown()`, the SDK makes one last upload run, of five seconds at most, and then removes what waits, tried
   * or not: with many waiting, the run can end before some are handed over. So a `disconnect` doesn't promise that
   * every summary reached your backend. With no user connected, as right after the
   * app starts, neither is a logout: what waits stays for the next connect. Null stops keeping summaries and removes
   * the stored ones.
   */
  setCallSummaryUploader(uploader: CallSummaryUploader | null): void {
    LokalCore.answerQuestions<{ json: string }>(CALL_SUMMARY_UPLOAD_QUESTION, uploader && (async ({ json }) => {
      const summary = callNumbers<CallSummaryJson>(json);
      // Text that isn't JSON never will be: no later try would work.
      if (summary === null) return { answer: 'give_up' };
      return { answer: await uploader(summary) };
    }));
  },

  /** The numbers so far of the call in progress. Null with no call, or before the provider's first numbers. */
  liveCallQuality(): CallQualityJson | null {
    const json = callingModule.liveCallQuality();
    return callNumbers(json);
  },

  /**
   * Calls the listener when the numbers of the call in progress change, and with null once the call is over. They
   * change a few times a second on some providers, as who speaks changes.
   */
  addLiveCallQualityListener(listener: (quality: CallQualityJson | null) => void): LokalSubscription {
    return callingModule.addListener('onLiveCallQualityChange', (event) => listener(callNumbers(event.json)));
  },

  /**
   * The provider's own numbers of the call in progress, so far: what a summary's `provider_stats` will hold. Their
   * keys differ by provider. Null with no call, or before the provider's first numbers.
   */
  liveProviderStats(): Record<string, unknown> | null {
    const json = callingModule.liveProviderStats();
    return callNumbers(json);
  },

  /** Calls the listener when the provider's own numbers of the call in progress change, and with null once the call is over. */
  addLiveProviderStatsListener(listener: (stats: Record<string, unknown> | null) => void): LokalSubscription {
    return callingModule.addListener('onLiveProviderStatsChange', (event) => listener(callNumbers(event.json)));
  },

  /**
   * Brings the user online with your backend's latest connect data, which the SDK asks your connect request provider
   * for. Each listed provider connects or takes its new data, and a connected provider the data no longer lists is
   * disconnected. Resolves once every change is done.
   *
   * When every provider the latest connect data listed is already connected, it resolves at once, each one online,
   * without asking your backend. Call it like that before each call. Pass `forceFetchConfig: true` to ask the backend
   * anyway, for example when you know its settings or providers changed.
   */
  connect(options: { forceFetchConfig?: boolean } = {}): Promise<ConnectResult> {
    return callingModule.connect(options.forceFetchConfig ?? false);
  },

  /**
   * Signs out of a provider on purpose, ending its calls. The SDK won't connect it again by itself until your app
   * calls `connect`. Rejects for a provider code the SDK doesn't know.
   */
  disconnect(provider: CallingProvider): Promise<CommandResult> {
    return callingModule.disconnect(provider);
  },

  /**
   * Closes every provider and releases their native SDKs, in the background. Calls end, and the SDK stops
   * connecting by itself. Your providers stay: a later `connect` works. Not for a closing screen.
   */
  shutdown(): void {
    callingModule.shutdown();
  },

  /**
   * Hands a push to the SDK: pass the data of every push your app's JS receives, such as an FCM data message's
   * `data`. Gives true when it's a calling push, which the SDK then handles; false for your app's own pushes. A push
   * can start the app with no screen, so set the connect request and credential providers at the top level of
   * `index.ts`, not in a component.
   */
  handlePush(data: Record<string, string>): boolean {
    return callingModule.handlePush(data);
  },

  /** Login status of every registered provider. */
  connections(): Record<CallingProvider, ProviderConnection> {
    return callingModule.connections();
  },

  /** Calls the listener with the login status of every registered provider, on each change. `connections()` gives it now. */
  addConnectionsListener(listener: (connections: Record<CallingProvider, ProviderConnection>) => void): LokalSubscription {
    return callingModule.addListener('onConnectionsChange', ({ connections }) => listener(connections));
  },

  /**
   * Starts a call with your backend's call data, as the parsed JSON object. Gives the call's handle at once; its
   * state and the events say how it goes. Throws if the SDK can't read the data, naming the bad key.
   */
  call(callData: Record<string, unknown>): CallHandle {
    return CallHandle.from(callingModule.call(bridgeJsonText(callData)));
  },

  /** The latest call, kept after it ends. An active call isn't replaced by a refused attempt. */
  currentCall(): CallHandle | null {
    const data = callingModule.currentCall();
    return data ? CallHandle.from(data) : null;
  },

  /** Calls the listener when the latest call changes. Native also sends the call now, as the listener starts. */
  addCurrentCallListener(listener: (call: CallHandle | null) => void): LokalSubscription {
    return callingModule.addListener('onCurrentCallChange', ({ call }) => listener(call ? CallHandle.from(call) : null));
  },

  /**
   * Android: calls the listener when the SDK's call notification (a tap, its full-screen alert, or Answer) opened the
   * app, with the call to show: the current call, still ongoing. One that came before the listener, as when the push
   * started the app, comes once the listener is added, so add it at startup. Never on iOS, where CallKit shows the call.
   */
  addOpenedForCallListener(listener: (call: CallHandle) => void): LokalSubscription {
    return callingModule.addListener('onOpenedForCall', ({ call }) => listener(CallHandle.from(call)));
  },

  /** The SDK's call events, in order. They aren't replayed: listen before you call. */
  addEventListener(listener: (event: CallingEvent) => void): LokalSubscription {
    return callingModule.addListener('onCallingEvent', (event) => listener(toCallingEvent(event)));
  },
};
