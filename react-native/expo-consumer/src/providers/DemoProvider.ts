import type { BackendMode, CredentialKey, DemoSettings } from '../data/DemoSettings.ts';
import type { JsonObject } from '../sdk/TestDocuments.ts';
import { agoraDemoProvider } from './agora/AgoraDemoProvider.ts';
import { streamDemoProvider } from './stream/StreamDemoProvider.ts';

/** What the test app's backend signs tokens with. The build's keys in the app, made-up ones in tests. */
export type ProviderKeys = {
  appId: string;
  token: (user: string, channel: string, lifetime: number) => string;
  /** Stream's API key, and its user token signer. */
  stream?: { apiKey: string; token: (user: string, lifetime: number) => string; serverToken?: () => string };
  /** Sends JSON to a server API. The app uses `fetch`. */
  post?: HttpPost;
};

export type HttpPost = (url: string, headers: Record<string, string>, body: string) => Promise<{ status: number; body: string }>;

/**
 * One field of the credentials screen. A `setting` is chosen by the tester, such as Agora's channel: always editable,
 * and changing it makes new credentials. The rest are keys and tokens: the demo makes them, and they are editable only
 * when entered by hand. `generatedLabel`: the read-only label one is shown with while the demo makes it; without it,
 * the field is hidden then.
 */
export type CredentialField = { key: CredentialKey; label: string; setting?: boolean; multiline?: boolean; generatedLabel?: string };

/** One entry of the connect data's `providers`. */
export type ProviderEntry = { provider: string; provider_data: JsonObject };

/**
 * Everything the test app needs from one calling provider: the JSON it gives the SDK, and what its backend does,
 * which the app plays. The rest of the app is the same for every provider and reaches one only through this.
 */
export type DemoProvider = {
  /** The SDK's provider code. */
  code: string;
  /** The provider's name, as the screens show it. */
  name: string;
  /** A user ID as the provider's data carries it. */
  userId(id: string): unknown;

  /** The connect data's entry for `setup`, with the credentials it holds: the default of the Inspector's connect document. */
  connectProvider(setup: DemoSettings): ProviderEntry;
  /** The `provider_data` of the Inspector's default call document. */
  callData(setup: DemoSettings): JsonObject;
  /** What answers a token request from the credentials `setup` holds. */
  tokenAnswer(setup: DemoSettings): JsonObject;
  /** A token answer the provider refuses, to test that failure. */
  invalidTokenAnswer: JsonObject;

  /** The login token `setup` holds, or empty text. */
  loginToken(setup: DemoSettings): string;
  /** Whether `setup` lacks a credential the provider can't connect without. */
  missingCredentials(setup: DemoSettings): boolean;
  /** The credentials in a connect entry's `provider_data`, as settings. Throws if the backend gave none. */
  readCredentials(providerData: JsonObject): Partial<DemoSettings>;

  /** The line at the top of the credentials screen. */
  setupNote: string;
  /** The line under the fields while `userId`'s credentials are entered by hand. */
  manualNote(userId: string): string;
  /** A short description of `setup` for the lobby's header, such as Agora's channel. */
  summary(setup: DemoSettings): string;
  /** What a new test user needs from this provider, shown when adding one. */
  newUserNote: string;
  /** Why a new test user can't have `id` with this provider, or null if they can. Absent when any ID will do. */
  newUserProblem?(id: string): string | null;
  /** The credentials screen's fields, in order. */
  fields(setup: DemoSettings): CredentialField[];

  /** A short name for a token request, from its data, for the timeline. */
  tokenTitle(data: JsonObject | undefined): string;
  /** What a call keeps of the backend's `provider_data` when the Inspector's call document is edited. */
  generatedCallData(providerData: JsonObject): JsonObject;
  /** What a call's `provider_data` must hold for a push, in words, for the error. */
  pushNeeds: string;
  /** A ring push's `provider_data` for a call made by `setup`'s user, or null if the call's data lacks what it needs. */
  ringPushData(setup: DemoSettings, callData: JsonObject): JsonObject | null;

  /** The backend's steps, played by the app. Each makes fresh data, where the members above use what `setup` holds. */
  backend: {
    /** The connect data's entry, with a new login token. */
    connectProvider(setup: DemoSettings, keys: ProviderKeys): ProviderEntry;
    /** A new call's `provider_data`. */
    callData(setup: DemoSettings, callId: string): JsonObject;
    /** The answer to a token request with this `data`. The request's user is checked before. */
    credentials(setup: DemoSettings, data: JsonObject, keys: ProviderKeys): JsonObject;
    /**
     * Ends the call as the backend does, with a message to the phones, and returns what it sent. Absent when the
     * provider's backend can't; the call screen offers it only when present.
     */
    endCall?(callId: string, providerData: JsonObject, keys: ProviderKeys): Promise<JsonObject>;
  };
};

/** The provider a backend mode calls through. */
export function providerFor(mode: BackendMode): DemoProvider {
  switch (mode) {
    case 'agora': return agoraDemoProvider;
    case 'stream': return streamDemoProvider;
  }
}

/** The provider with this SDK code, as a call names it, or null if the test app has none. */
export function providerOfCode(code: string): DemoProvider | null {
  return [agoraDemoProvider, streamDemoProvider].find((provider) => provider.code === code) ?? null;
}
