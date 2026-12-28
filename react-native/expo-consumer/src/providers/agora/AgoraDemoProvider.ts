import type { DemoSettings } from '../../data/DemoSettings.ts';
import type { JsonObject } from '../../sdk/TestDocuments.ts';
import type { DemoProvider, ProviderEntry } from '../DemoProvider.ts';
import { DEFAULT_CHANNEL } from './LocalTokenSource.ts';
import { agoraUserId, tokenItems } from './TokenRequests.ts';

function connectProvider(appId: string, userId: string, rtmToken: string): ProviderEntry {
  return { provider: 'agora', provider_data: { app_id: appId, user_id: agoraUserId(userId), rtm_token: rtmToken } };
}

/** Agora: a channel to set, and an App ID and one combined token, for Signaling (RTM) and audio (RTC). */
export const agoraDemoProvider: DemoProvider = {
  code: 'agora',
  name: 'Agora',
  userId: agoraUserId,

  connectProvider: (setup) => connectProvider(setup.appId, setup.userId, setup.rtmToken),
  callData: (setup) => ({ peer_id: agoraUserId(setup.partnerId) }),
  tokenAnswer: (setup) => ({ rtm_token: setup.rtmToken, rtc_token: setup.rtcToken }),
  invalidTokenAnswer: { rtm_token: 'invalid', rtc_token: 'invalid' },

  loginToken: (setup) => setup.rtmToken,
  missingCredentials: (setup) => !setup.appId.trim() || !setup.rtmToken.trim(),
  readCredentials(data): Partial<DemoSettings> {
    if (typeof data.app_id !== 'string' || typeof data.rtm_token !== 'string') throw new Error('The backend returned no App ID or token.');
    return { appId: data.app_id, rtmToken: data.rtm_token, rtcToken: data.rtm_token };
  },

  setupNote: 'Generate tokens here or enter your own for this user and channel.',
  manualNote: (userId) => `Use tokens for user ${userId} and the channel above. A combined RTC + RTM token can go in both ` +
    'fields. Manual tokens are used as entered; replace them when they expire.',
  summary: (setup) => setup.channel ? `channel ${setup.channel}` : 'a new room per call',
  // The SDK's Agora data carries a user ID as a number, within Agora's own range.
  newUserProblem(id) {
    const number = agoraUserId(id);
    return typeof number === 'number' && number >= 1 && number <= 4294967295 ? null
      : 'Agora needs a number from 1 to 4294967295 as the ID, with no leading zeros.';
  },
  newUserNote: 'Use a number from 1 to 4294967295 as the ID: Agora knows users by number. Agora needs no setup, and the demo makes its tokens.',
  fields: () => [
    { key: 'channel', label: 'RTC channel', setting: true },
    { key: 'appId', label: 'Agora App ID' },
    // The demo's token is one combined token, so only one is shown while the demo makes it.
    { key: 'rtmToken', label: 'RTM token', multiline: true, generatedLabel: 'RTC + RTM token' },
    { key: 'rtcToken', label: 'RTC token', multiline: true },
  ],

  tokenTitle(data) {
    const scopes = tokenItems(data).map((item) => String(item.scope ?? 'unknown'));
    return `${scopes.join(' and ') || 'unknown'} token${scopes.length > 1 ? 's' : ''}`;
  },
  generatedCallData: (providerData) => ({ channel_name: providerData.channel_name }),
  pushNeeds: 'the call peer and channel_name',
  ringPushData: (setup, callData) => typeof callData.channel_name === 'string'
    ? { caller_id: agoraUserId(setup.userId), channel_name: callData.channel_name } : null,

  backend: {
    connectProvider: (setup, keys) => connectProvider(keys.appId, setup.userId, keys.token(setup.userId, setup.channel || DEFAULT_CHANNEL, setup.lifetime)),
    // A channel the tester typed is the call's room. With none, or with the one the screen starts with, each call gets
    // a room of its own: two calls at once in one room would hear each other. Tokens entered by hand are for the
    // channel on screen, so that one is kept as it is.
    callData: (setup, callId) => ({
      peer_id: agoraUserId(setup.partnerId),
      channel_name: !setup.channel || (setup.channel === DEFAULT_CHANNEL && !setup.manualCredentials) ? callId : setup.channel,
      ...(setup.manualCredentials ? { rtc_token: setup.rtcToken } : {}),
    }),
    credentials(setup, data, keys) {
      // One combined token answers every item: for the call's channel when a media token is asked for.
      const items = tokenItems(data);
      const listed = Array.isArray(data.tokens) ? data.tokens.length : 0;
      if (listed === 0 || items.length !== listed || !items.every((item) => item.scope === 'signaling' || item.scope === 'media')) {
        throw new Error('The token request needs a list of tokens, each with a valid scope.');
      }
      const media = items.find((item) => item.scope === 'media');
      if (media && typeof media.channel_name !== 'string') throw new Error('The media token request needs its channel_name.');
      const channel = media ? String(media.channel_name) : setup.channel || DEFAULT_CHANNEL;
      const token = keys.token(setup.userId, channel, setup.lifetime);
      return { rtm_token: token, rtc_token: token };
    },
  },
};
