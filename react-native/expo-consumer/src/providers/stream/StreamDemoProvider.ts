import type { DemoSettings } from '../../data/DemoSettings.ts';
import type { DemoProvider, HttpPost, ProviderKeys } from '../DemoProvider.ts';
import {
  STREAM_API, STREAM_CALL_TYPE, STREAM_INVALID_TOKEN_ANSWER, STREAM_SERVER_ID, streamCallData, streamConnectProvider, streamCredentials,
  streamEndEvent, streamRingPushData, streamServerUser, streamTokenAnswer,
} from './StreamDocuments.ts';

const fetchPost: HttpPost = async (url, headers, body) => {
  const answer = await fetch(url, { method: 'POST', headers, body });
  return { status: answer.status, body: await answer.text() };
};

/** The backend's Stream keys. Tests that never use Stream give none. */
function streamKeys(keys: ProviderKeys): NonNullable<ProviderKeys['stream']> {
  if (!keys.stream) throw new Error('This backend has no Stream API key and secret.');
  return keys.stream;
}

/**
 * Stream: an API key and one user token, which the app signs as the backend. A call needs nothing made first: its ID
 * in Stream is the call's own ID. Stream creates a user when they first connect, so both users must have signed in
 * once before one can ring the other. The JSON shapes are in StreamDocuments.ts.
 */
export const streamDemoProvider: DemoProvider = {
  code: 'stream',
  name: 'Stream',
  // Stream's user IDs are text, as they are entered.
  userId: (id) => id,

  connectProvider: (setup) => streamConnectProvider({ apiKey: setup.streamApiKey, userId: setup.userId, userToken: setup.streamUserToken, serverId: STREAM_SERVER_ID }),
  callData: (setup) => streamCallData(setup.partnerId),
  tokenAnswer: (setup) => streamTokenAnswer(setup.streamUserToken),
  invalidTokenAnswer: STREAM_INVALID_TOKEN_ANSWER,

  loginToken: (setup) => setup.streamUserToken,
  missingCredentials: (setup) => !setup.streamApiKey.trim() || !setup.streamUserToken.trim(),
  readCredentials(data): Partial<DemoSettings> {
    const credentials = streamCredentials(data);
    if (!credentials) throw new Error('The backend returned no API key or token.');
    return { streamApiKey: credentials.apiKey, streamUserToken: credentials.userToken };
  },

  setupNote: 'Generate a user token here or enter your own for this user.',
  manualNote: (userId) => `Use a token for user ${userId}. A manual token is used as entered; replace it when it expires.`,
  summary: () => `call type ${STREAM_CALL_TYPE}`,
  newUserNote: 'Stream creates a user when they first sign in. Sign both users in once before one calls the other.',
  fields: () => [
    { key: 'streamApiKey', label: 'Stream API key', generatedLabel: 'Stream API key' },
    { key: 'streamUserToken', label: 'User token', multiline: true, generatedLabel: 'User token' },
  ],

  tokenTitle: () => 'user token',
  // Nothing of the backend's call data is tied to the call: an edited document replaces all of it.
  generatedCallData: () => ({}),
  pushNeeds: 'the call peer',
  ringPushData: (_setup, callData) => streamRingPushData(callData),

  backend: {
    connectProvider(setup, keys) {
      const stream = streamKeys(keys);
      return streamConnectProvider({ apiKey: stream.apiKey, userId: setup.userId, userToken: stream.token(setup.userId, setup.lifetime), serverId: STREAM_SERVER_ID });
    },
    callData: (setup) => streamCallData(setup.partnerId),
    credentials: (setup, _data, keys) => streamTokenAnswer(streamKeys(keys).token(setup.userId, setup.lifetime)),
    /** Sends the call a custom event from the backend's own user. */
    async endCall(callId, providerData, keys) {
      const stream = streamKeys(keys);
      if (!stream.serverToken) throw new Error('This backend has no Stream server token.');
      const send = keys.post ?? fetchPost;
      const post = async (path: string, body: object) => {
        const answer = await send(`${STREAM_API}/${path}?api_key=${stream.apiKey}`,
          { Authorization: stream.serverToken?.() ?? '', 'stream-auth-type': 'jwt', 'Content-Type': 'application/json' }, JSON.stringify(body));
        if (answer.status < 200 || answer.status > 299) throw new Error(`Stream answered ${answer.status} to ${path}: ${answer.body}`);
      };
      const type = typeof providerData.stream_call_type === 'string' ? providerData.stream_call_type : STREAM_CALL_TYPE;
      // Creating a user that exists changes nothing.
      await post('users', streamServerUser(STREAM_SERVER_ID));
      const event = streamEndEvent(callId, STREAM_SERVER_ID);
      await post(`video/call/${type}/${callId}/event`, event);
      return event;
    },
  },
};
