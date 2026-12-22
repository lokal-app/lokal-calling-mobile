import type { DemoSettings } from '../data/DemoSettings';
import { isObject, type JsonObject } from '../sdk/TestDocuments.ts';
import type { DemoTimeline } from '../timeline/DemoTimeline';
import { providerFor } from '../providers/DemoProvider.ts';

export const PUSH_LOG_PREFIX = '[RNCallingPush] ';
export type SimulatedPush = { to: string; push: JsonObject };

export class DemoPushSimulation {
  private readonly timeline: DemoTimeline;
  private readonly emit: (push: SimulatedPush) => void;
  private readonly received: () => Record<string, string> | null;
  private readonly now: () => number;

  constructor(timeline: DemoTimeline, options: {
    emit?: (push: SimulatedPush) => void;
    received?: () => Record<string, string> | null;
    now?: () => number;
  } = {}) {
    this.timeline = timeline;
    this.emit = options.emit ?? ((value) => console.log(PUSH_LOG_PREFIX + JSON.stringify(value)));
    this.received = options.received ?? (() => null);
    this.now = options.now ?? Date.now;
  }

  send(action: 'ring' | 'cancel', setup: DemoSettings, call: JsonObject, ringMillis: number): void {
    const provider = providerFor(setup.backendMode);
    const ringData = isObject(call.provider_data) ? provider.ringPushData(setup, call.provider_data) : null;
    if (!isObject(call.provider_data) || call.provider_data.peer_id === undefined || ringData === null) {
      throw new Error(`A simulated push needs ${provider.pushNeeds}.`);
    }
    const push: JsonObject = { version: 1, action, call_id: call.call_id, provider: provider.code };
    if (action === 'ring') {
      push.call_type = call.call_type ?? 'audio';
      push.expires_at = this.now() + Math.min(60_000, Math.max(1_000, ringMillis));
      push.provider_data = ringData;
      if (isObject(call.metadata)) push.metadata = call.metadata;
      const title = typeof call.title === 'string' ? call.title : setup.userName;
      if (setup.pushName) push.title = title.replace('from the call data', 'from the ring push');
      if (setup.pushPhoto) push.image_url = `https://ui-avatars.com/api/?size=256&format=png&background=1E3A8A&color=FFFFFF&name=${encodeURIComponent(title.split(' · ')[0])}`;
    } else if (setup.cancelReason) push.reason = setup.cancelReason;
    const envelope = { to: String(call.provider_data.peer_id), push };
    this.timeline.record('backend', 'Push for the backend', envelope, String(call.call_id),
      { summary: `${action} · optional relay to ${envelope.to}`, tone: 'info' });
    this.emit(envelope);
  }

  lastReceived(): Record<string, string> {
    const data = this.received();
    if (!data?.lokal_calling) throw new Error('No simulated push received on this phone yet. Run the optional push relay first.');
    return data;
  }
}
