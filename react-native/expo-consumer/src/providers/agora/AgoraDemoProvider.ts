import type { DemoSettings } from '../../data/DemoSettings.ts';
import type { JsonObject } from '../../sdk/TestDocuments.ts';
import type { DemoProvider, ProviderEntry } from '../DemoProvider.ts';
import { DEFAULT_CHANNEL } from './LocalTokenSource.ts';
import { agoraUserId, tokenItems } from './TokenRequests.ts';

function connectProvider(appId: string, userId: string, rtmToken: string): ProviderEntry {
  return { provider: 'agora', provider_data: { app_id: appId, user_id: agoraUserId(userId), rtm_token: rtmToken } };
}

/** Agora: an App ID and one combined token, for Signaling (RTM) and audio (RTC). Each call gets a room of its own. */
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

  setupNote: () => 'This demo generates fresh Agora tokens on the phone. You can also enter them by hand.',
  fields: () => [
    { key: 'appId', label: 'App ID', manualOnly: true },
    { key: 'rtmToken', label: 'Signaling token (RTM)', multiline: true },
    { key: 'rtcToken', label: 'Audio token (RTC)', multiline: true, manualOnly: true },
    { key: 'channel', label: 'Channel', manualOnly: true, note: 'Calls use this channel. Leave it empty to get a new room for each call.' },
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
    connectProvider: (setup, keys) => connectProvider(keys.appId, setup.userId, keys.token(setup.userId, DEFAULT_CHANNEL, setup.lifetime)),
    callData: (setup, callId) => ({
      peer_id: agoraUserId(setup.partnerId),
      channel_name: setup.manualCredentials && setup.channel ? setup.channel : callId,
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
      const channel = media ? String(media.channel_name) : DEFAULT_CHANNEL;
      const token = keys.token(setup.userId, channel, setup.lifetime);
      return { rtm_token: token, rtc_token: token };
    },
  },
};
