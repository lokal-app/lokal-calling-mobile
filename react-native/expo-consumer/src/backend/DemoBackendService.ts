import { callingSettings, type DemoSettings } from '../data/DemoSettings.ts';
import { DEFAULT_CHANNEL } from '../providers/agora/LocalTokenSource.ts';
import { agoraUserId, tokenItems } from '../providers/agora/TokenRequests.ts';

type CredentialRequest = { provider?: unknown; data?: Record<string, unknown> };
export type BackendDependencies = {
  appId: string;
  token: (user: string, channel: string, lifetime: number) => string;
  wait?: (millis: number) => Promise<void>;
  callId?: () => string;
};

export class DemoBackendService {
  private readonly created = new Set<string>();
  private readonly dependencies: BackendDependencies;

  constructor(dependencies: BackendDependencies) { this.dependencies = dependencies; }

  async userReady(setup: DemoSettings): Promise<boolean> {
    await this.step(setup, false, '');
    return setup.backendMode !== 'agora-strict' || this.created.has(setup.userId);
  }

  async createUser(setup: DemoSettings): Promise<void> {
    await this.step(setup, setup.failUsers, 'The backend refused to create the user (test switch).');
    this.created.add(setup.userId);
  }

  /**
   * After a restart: the user this phone was connected as. The users made here live in memory only, and a strict
   * user was made before it connected, so it counts as made again. Without it, a call that wakes the closed app fails.
   */
  restoreUser(setup: DemoSettings): void {
    if (setup.backendMode === 'agora-strict') this.created.add(setup.userId);
  }

  async connect(setup: DemoSettings) {
    await this.ready(setup);
    await this.step(setup, setup.failTokens, 'The backend refused to issue a token (test switch).');
    const token = this.dependencies.token(setup.userId, DEFAULT_CHANNEL, setup.lifetime);
    return { settings: callingSettings(setup),
      providers: [{ provider: 'agora', provider_data: { app_id: this.dependencies.appId, user_id: agoraUserId(setup.userId), rtm_token: token } }] };
  }

  async call(setup: DemoSettings) {
    await this.ready(setup);
    await this.step(setup, setup.failRooms, "The backend couldn't make a room (test switch).");
    if (!setup.partnerId || setup.partnerId === setup.userId) throw new Error('Choose another test user.');
    const id = this.dependencies.callId?.() ?? `rn-${Date.now()}-${Math.random().toString(36).slice(2)}-${Math.random().toString(36).slice(2)}`;
    const channel = setup.manualCredentials && setup.channel ? setup.channel : id;
    return { call_id: id, provider: 'agora', call_type: 'audio', push_wakes_callee: true,
      title: `${setup.userName} · from the call data`,
      image_url: `https://ui-avatars.com/api/?size=256&format=png&background=166534&color=FFFFFF&name=${encodeURIComponent(setup.userName)}`,
      provider_data: { peer_id: agoraUserId(setup.partnerId), channel_name: channel, ...(setup.manualCredentials ? { rtc_token: setup.rtcToken } : {}) },
      metadata: { caller_name: setup.userName, caller: { user_id: setup.userId } } };
  }

  async credentials(setup: DemoSettings, request: CredentialRequest) {
    if (request.provider !== 'agora') throw new Error('This token request is not for Agora.');
    const data = request.data ?? {};
    if (data.user_id !== agoraUserId(setup.userId)) throw new Error('The token request must belong to the connected user.');
    await this.ready(setup);
    await this.step(setup, setup.failTokens, 'The backend refused to issue a token (test switch).');
    // One combined token answers every item: for the call's channel when a media token is asked for.
    const items = tokenItems(data);
    const listed = Array.isArray(data.tokens) ? data.tokens.length : 0;
    if (listed === 0 || items.length !== listed || !items.every((item) => item.scope === 'signaling' || item.scope === 'media')) {
      throw new Error('The token request needs a list of tokens, each with a valid scope.');
    }
    const media = items.find((item) => item.scope === 'media');
    if (media && typeof media.channel_name !== 'string') throw new Error('The media token request needs its channel_name.');
    const channel = media ? String(media.channel_name) : DEFAULT_CHANNEL;
    const token = this.dependencies.token(setup.userId, channel, setup.lifetime);
    return { rtm_token: token, rtc_token: token };
  }

  private async ready(setup: DemoSettings): Promise<void> {
    if (setup.backendMode === 'agora-strict' && !this.created.has(setup.userId)) throw new Error(`Create user ${setup.userId} first.`);
  }

  private async step(setup: DemoSettings, fail: boolean, message: string): Promise<void> {
    if (setup.backendMode !== 'agora-strict') return;
    await (this.dependencies.wait?.(1000) ?? new Promise<void>((resolve) => setTimeout(resolve, 1000)));
    if (fail) throw new Error(message);
  }
}
