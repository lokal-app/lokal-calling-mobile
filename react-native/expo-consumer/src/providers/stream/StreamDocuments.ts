import { isObject, type JsonObject } from '../../sdk/TestDocuments.ts';

// Every piece of JSON the test app exchanges with the SDK for Stream, in one place. The shapes are not agreed with
// the backend team yet. The contract file, test-fixtures/backend-json.json, has the same shapes in its `stream`
// section, and BackendJsonFixture.test.ts holds this file to it. Change the two together.

/** Stream's call type for the test app's calls. It holds the call's settings in Stream's dashboard. */
export const STREAM_CALL_TYPE = 'default';
/** The Stream user the test app's backend would send its own messages as. */
export const STREAM_SERVER_ID = 'lokal-demo-server';

/** What the connect data needs for Stream. User IDs are text for Stream, as they are entered. */
export type StreamConnect = { apiKey: string; userId: string; userToken: string; serverId?: string; joinWhileRinging?: boolean };

/** One entry of the connect data's `providers`. */
export function streamConnectProvider(connect: StreamConnect): { provider: string; provider_data: JsonObject } {
  return { provider: 'stream', provider_data: {
    api_key: connect.apiKey, user_id: connect.userId, user_token: connect.userToken,
    ...(connect.serverId === undefined ? {} : { server_id: connect.serverId }),
    ...(connect.joinWhileRinging === undefined ? {} : { join_while_ringing: connect.joinWhileRinging }),
  } };
}

/** A call's `provider_data`: who to ring. The call's ID in Stream is the call's own ID. */
export function streamCallData(peerId: string, callType: string = STREAM_CALL_TYPE): JsonObject {
  return { peer_id: peerId, stream_call_type: callType };
}

/** A ring push's `provider_data`, from the call's. Stream has the rest: who is calling, and the call's own data. */
export function streamRingPushData(callData: JsonObject): JsonObject {
  return { stream_call_type: typeof callData.stream_call_type === 'string' ? callData.stream_call_type : STREAM_CALL_TYPE };
}

/** The answer to a token request. */
export function streamTokenAnswer(userToken: string): JsonObject {
  return { user_token: userToken };
}

/** A token answer Stream refuses, to test that failure. */
export const STREAM_INVALID_TOKEN_ANSWER: JsonObject = { user_token: 'invalid' };

/** The user a Stream token request is for, from its data `{"user_id": ...}`, or undefined if it names none. */
export function streamTokenUser(data: JsonObject | undefined): string | undefined {
  return typeof data?.user_id === 'string' ? data.user_id : undefined;
}

/** Stream's credentials, read from a connect provider's `provider_data`, or undefined if either is missing. */
export function streamCredentials(providerData: unknown): { apiKey: string; userToken: string } | undefined {
  if (!isObject(providerData) || typeof providerData.api_key !== 'string' || typeof providerData.user_token !== 'string') return undefined;
  return { apiKey: providerData.api_key, userToken: providerData.user_token };
}

/** Where the backend calls Stream's server API. */
export const STREAM_API = 'https://video.stream-io-api.com/api/v2';

/** The body that creates the backend's own user. Stream refuses an event from a user it doesn't know. */
export function streamServerUser(serverId: string): JsonObject {
  return { users: { [serverId]: { id: serverId } } };
}

/** The custom event that ends a call from the backend: the SDK's "end", and a message for the app. */
export function streamEndEvent(callId: string, serverId: string): JsonObject {
  return { user_id: serverId, custom: {
    lokal_calling: { call_id: callId, action: 'end' },
    app: { type: 'CALL_ENDED', reason: 'demo' },
  } };
}
