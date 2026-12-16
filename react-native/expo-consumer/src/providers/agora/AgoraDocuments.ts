import { callingSettings, type DemoSettings } from '../../data/DemoSettings.ts';
import type { JsonObject, TestDocument } from '../../sdk/TestDocuments';
import { agoraUserId } from './TokenRequests.ts';

export function defaultDocument(document: TestDocument, setup: DemoSettings): JsonObject {
  switch (document) {
    case 'connect': return { settings: callingSettings(setup),
      providers: [{ provider: 'agora', provider_data: { app_id: setup.appId, user_id: agoraUserId(setup.userId), rtm_token: setup.rtmToken } }] };
    case 'call': return { call_type: 'audio', push_wakes_callee: true,
      provider_data: { peer_id: agoraUserId(setup.partnerId) }, title: `${setup.userName} · from the call data`,
      image_url: `https://ui-avatars.com/api/?size=256&format=png&background=166534&color=FFFFFF&name=${encodeURIComponent(setup.userName)}`,
      metadata: { caller_name: setup.userName } };
    case 'tokens': return { rtm_token: setup.rtmToken, rtc_token: setup.rtcToken };
  }
}
