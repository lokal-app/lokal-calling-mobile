import { callingSettings, type BackendMode, type DemoSettings } from '../data/DemoSettings.ts';
import { providerFor, providerOfCode, type ProviderKeys } from '../providers/DemoProvider.ts';

type CredentialRequest = { provider?: unknown; data?: Record<string, unknown> };
export type BackendDependencies = ProviderKeys & {
  callId?: () => string;
};

export class DemoBackendService {
  private readonly dependencies: BackendDependencies;

  constructor(dependencies: BackendDependencies) { this.dependencies = dependencies; }

  async connect(setup: DemoSettings) {
    return { settings: callingSettings(setup), providers: [providerFor(setup.backendMode).backend.connectProvider(setup, this.dependencies)] };
  }

  /** The connect data's entry for `mode`, another provider `setup`'s user signs in to, with a new login token. */
  async connectEntry(setup: DemoSettings, mode: BackendMode) {
    return providerFor(mode).backend.connectProvider({ ...setup, backendMode: mode }, this.dependencies);
  }

  async call(setup: DemoSettings) {
    if (!setup.partnerId || setup.partnerId === setup.userId) throw new Error('Choose another test user.');
    const id = this.dependencies.callId?.() ?? `rn-${Date.now()}-${Math.random().toString(36).slice(2)}-${Math.random().toString(36).slice(2)}`;
    const provider = providerFor(setup.backendMode);
    return { call_id: id, provider: provider.code, call_type: 'audio', push_wakes_callee: true,
      title: `${setup.userName} · from the call data`,
      image_url: `https://ui-avatars.com/api/?size=256&format=png&background=166534&color=FFFFFF&name=${encodeURIComponent(setup.userName)}`,
      provider_data: provider.backend.callData(setup, id),
      metadata: { caller_name: setup.userName, caller: { user_id: setup.userId } } };
  }

  async credentials(setup: DemoSettings, request: CredentialRequest) {
    const provider = providerFor(setup.backendMode);
    if (request.provider !== provider.code) throw new Error(`This token request is not for ${provider.name}.`);
    const data = request.data ?? {};
    if (data.user_id !== provider.userId(setup.userId)) throw new Error('The token request must belong to the connected user.');
    return provider.backend.credentials(setup, data, this.dependencies);
  }

  /**
   * Ends the call as the backend does, and returns what it sent. `providerCode` is the call's own provider: the form
   * may name another by then.
   */
  async endCall(providerCode: string, callId: string, providerData: Record<string, unknown>) {
    const provider = providerOfCode(providerCode);
    if (!provider) throw new Error(`The test app has no backend for ${providerCode}.`);
    if (!provider.backend.endCall) throw new Error(`The ${provider.name} backend can't end a call.`);
    return provider.backend.endCall(callId, providerData, this.dependencies);
  }
}
