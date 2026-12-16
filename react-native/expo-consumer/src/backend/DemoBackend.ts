import type { CredentialRequest } from '@lokal-dev/react-native-calling';
import type { DemoSettings } from '../data/DemoSettings';
import type { JsonObject } from '../sdk/TestDocuments';
import type { DemoTimeline } from '../timeline/DemoTimeline';
import { DemoBackendService, type BackendDependencies } from './DemoBackendService.ts';
import { tokenCallId } from '../providers/agora/TokenRequests.ts';

/** The demo plays its backend locally, including strict-mode delays and failures. */
export class DemoBackend {
  private readonly timeline: DemoTimeline;
  private readonly service: DemoBackendService;

  constructor(timeline: DemoTimeline, dependencies: BackendDependencies) {
    this.timeline = timeline;
    this.service = new DemoBackendService(dependencies);
  }

  /** After a restart: the connected user, which a strict backend made before. */
  restoreUser(setup: DemoSettings): void { this.service.restoreUser(setup); }
  userReady(setup: DemoSettings): Promise<JsonObject> {
    return this.exchange('User status', { setup }, async () => ({ ready: await this.service.userReady(setup) }));
  }
  createUser(setup: DemoSettings): Promise<JsonObject> {
    return this.exchange('Create user', { setup }, async () => { await this.service.createUser(setup); return { created: true }; });
  }
  connect(setup: DemoSettings): Promise<JsonObject> { return this.exchange('Connect data', { setup }, () => this.service.connect(setup)); }
  call(setup: DemoSettings): Promise<JsonObject> { return this.exchange('Call data', { setup }, () => this.service.call(setup)); }
  credentials(setup: DemoSettings, request: CredentialRequest): Promise<JsonObject> {
    const callId = tokenCallId(request.data);
    return this.exchange('Credentials', { setup, request }, () => this.service.credentials(setup, request), callId);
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
