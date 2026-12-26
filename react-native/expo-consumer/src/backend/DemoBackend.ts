import type { CredentialRequest } from '@lokal-dev/react-native-calling';
import type { BackendMode, DemoSettings } from '../data/DemoSettings';
import type { JsonObject } from '../sdk/TestDocuments';
import type { DemoTimeline } from '../timeline/DemoTimeline';
import { DemoBackendService, type BackendDependencies } from './DemoBackendService.ts';
import { tokenCallId } from '../providers/agora/TokenRequests.ts';

/** The demo plays its backend locally, and records each exchange in the timeline. */
export class DemoBackend {
  private readonly timeline: DemoTimeline;
  private readonly service: DemoBackendService;

  constructor(timeline: DemoTimeline, dependencies: BackendDependencies) {
    this.timeline = timeline;
    this.service = new DemoBackendService(dependencies);
  }

  connect(setup: DemoSettings): Promise<JsonObject> { return this.exchange('Connect data', { setup }, () => this.service.connect(setup)); }
  connectEntry(setup: DemoSettings, mode: BackendMode): Promise<JsonObject> { return this.exchange(`Connect entry for ${mode}`, { setup, mode }, () => this.service.connectEntry(setup, mode)); }
  call(setup: DemoSettings): Promise<JsonObject> { return this.exchange('Call data', { setup }, () => this.service.call(setup)); }
  credentials(setup: DemoSettings, request: CredentialRequest): Promise<JsonObject> {
    const callId = tokenCallId(request.data);
    return this.exchange('Credentials', { setup, request }, () => this.service.credentials(setup, request), callId);
  }
  endCall(providerCode: string, callId: string, providerData: JsonObject): Promise<JsonObject> {
    return this.exchange('End call', { provider: providerCode, callId }, () => this.service.endCall(providerCode, callId, providerData), callId);
  }

  private async exchange(title: string, input: object, operation: () => Promise<JsonObject>, callId?: string): Promise<JsonObject> {
    const started = Date.now();
    try {
      const output = await operation();
      const observedCallId = callId ?? (typeof output.call_id === 'string' ? output.call_id : undefined);
      this.timeline.record('backend', title, { input, output, elapsedMillis: Date.now() - started }, observedCallId,
        { summary: `Done locally · ${Date.now() - started} ms`, tone: 'good' });
      return output;
    } catch (error) {
      this.timeline.record('backend', title, { input, output: null, error: error instanceof Error ? error.stack : String(error), elapsedMillis: Date.now() - started }, callId,
        { summary: `Failed · ${String(error)}`, tone: 'bad' });
      throw error;
    }
  }
}
