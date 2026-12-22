import type { LokalCalling, CallHandle, ConfigurableProviders, CredentialRequest } from '@lokal-dev/react-native-calling';

import type { DemoBackend } from '../backend/DemoBackend';
import type { DemoSettings } from '../data/DemoSettings';
import { tokenCallId } from '../providers/agora/TokenRequests.ts';
import { defaultDocument } from '../providers/DemoDocuments.ts';
import { providerFor } from '../providers/DemoProvider.ts';
import { answerTokens } from '../providers/TokenAnswers.ts';
import { isObject, type JsonObject } from '../sdk/TestDocuments.ts';
import type { DemoTimeline } from '../timeline/DemoTimeline';
import type { DemoSession } from './DemoSession';
import type { InspectorController } from './InspectorController';
import { DemoPushSimulation } from '../push/DemoPushSimulation.ts';

type CallingSdk = Pick<typeof LokalCalling, 'connect' | 'disconnect' | 'shutdown' | 'call' | 'handlePush'>;
type CallBackend = Pick<DemoBackend, 'connect' | 'credentials' | 'call'> & Partial<Pick<DemoBackend, 'endCall'>>;
type ConnectAttempt = { setup: DemoSettings; data: JsonObject | null };
type OutgoingCall = { setup: DemoSettings; data: JsonObject; ringMillis: number };

export class CallController {
  private readonly session: () => DemoSession;
  private readonly backend: CallBackend;
  private readonly sdk: CallingSdk;
  private readonly timeline: DemoTimeline;
  private readonly inspector: InspectorController;
  private readonly pushes: DemoPushSimulation;
  private pendingConnect: ConnectAttempt | null = null;
  private appliedRingMillis = 30_000;
  private connectEpoch = 0;
  private callEpoch = 0;
  private lastStarted: CallHandle | null = null;
  private readonly outgoing = new Map<string, OutgoingCall>();

  constructor(session: () => DemoSession, backend: CallBackend, timeline: DemoTimeline, inspector: InspectorController, sdk: CallingSdk, pushes = new DemoPushSimulation(timeline)) {
    this.session = session; this.backend = backend; this.sdk = sdk; this.timeline = timeline; this.inspector = inspector;
    this.pushes = pushes;
  }

  connect = async () => {
    const setup = this.session().getSnapshot();
    const epoch = ++this.connectEpoch;
    const attempt: ConnectAttempt = { setup, data: null };
    this.pendingConnect = attempt;
    this.inspector.update({ connecting: true });
    try {
      // The demo's own data, maybe edited: always applied, even when connected already.
      const result = await this.sdk.connect({ forceFetchConfig: true });
      const outcome = result.type === 'applied' ? result.providers[providerFor(setup.backendMode).code]?.type : undefined;
      if (epoch === this.connectEpoch && (outcome === 'online' || outcome === 'after_call')) {
        this.session().connected(setup);
        const settings = attempt.data?.settings;
        this.appliedRingMillis = isObject(settings) && typeof settings.incoming_call_ring_timeout_millis === 'number'
          ? settings.incoming_call_ring_timeout_millis : 30_000;
      }
      this.inspector.update({ lastConnect: { request: attempt.data, result, at: Date.now() } });
      return result;
    } finally {
      if (this.pendingConnect === attempt) this.pendingConnect = null;
      if (epoch === this.connectEpoch) this.inspector.update({ connecting: false });
    }
  };

  disconnect = async () => {
    const [first, ...others] = this.providers();
    this.connectEpoch++; this.cancelPreparation(); this.inspector.update({ connecting: false });
    const result = await this.sdk.disconnect(first);
    for (const code of others) await this.sdk.disconnect(code);
    return result;
  };
  shutdown = (): void => { this.connectEpoch++; this.cancelPreparation(); this.inspector.update({ connecting: false }); this.sdk.shutdown(); };
  /**
   * The providers to disconnect: the one the demo is set to, which a connect in progress signs in to, and the one
   * this phone last connected with, when the form names another by then.
   */
  private providers(): string[] {
    const session = this.session();
    const set = (this.pendingConnect?.setup ?? session.getSnapshot()).backendMode;
    return [...new Set([set, session.connectionSetup().backendMode].map((mode) => providerFor(mode).code))];
  }
  cancelPreparation = (): void => { this.callEpoch++; this.inspector.update({ preparingCall: false }); };

  async connectData(providers: ConfigurableProviders): Promise<JsonObject> {
    const session = this.session();
    const attempt = this.pendingConnect;
    // The step mode is a test switch: the latest choice applies, even to the connected user's data.
    const setup = { ...(attempt?.setup ?? session.connectionSetup()), stepMode: session.getSnapshot().stepMode };
    this.inspector.update({ connectRequests: this.inspector.getSnapshot().connectRequests + 1 });
    const fallback = setup.manualCredentials || (this.pendingConnect !== null && providerFor(setup.backendMode).loginToken(setup) !== '')
      ? defaultDocument('connect', setup)
      : await this.backend.connect(setup);
    const data = session.documents.read('connect', fallback);
    if (attempt) attempt.data = data;
    this.inspector.update({ connectData: data });
    this.timeline.record('command', 'connect request provider', { request: providers, answer: data }, undefined,
      { summary: `Connect data for ${setup.userId}`, tone: 'good' });
    return data;
  }

  async credentials(request: CredentialRequest): Promise<JsonObject> {
    const session = this.session();
    const connected = session.connectionSetup();
    const pending = this.pendingConnect?.setup;
    // The request's own provider decides whose credentials answer it: the user of a connect in progress, else the
    // connected user. Another provider's setup would give it tokens it can't use.
    const asked = (setup: DemoSettings) => providerFor(setup.backendMode).code === request.provider;
    const identity = pending && asked(pending) && String(pending.userId) === String(request.data.user_id) ? pending
      : asked(connected) ? connected : null;
    this.inspector.update({ credentialRequests: this.inspector.getSnapshot().credentialRequests + 1,
      lastCredentialRequest: JSON.stringify(request, null, 2) });
    if (!identity) {
      const error = new Error(`This token request is for ${request.provider}, which this phone isn't set up for.`);
      this.timeline.record('token', 'token request', { request, error: error.stack }, tokenCallId(request.data),
        { summary: `Threw ${String(error)}`, tone: 'bad' });
      throw error;
    }
    const controls = session.getSnapshot();
    const setup = { ...identity, tokenAnswer: controls.tokenAnswer,
      lifetime: controls.renewalLifetime ?? identity.lifetime };
    const callId = tokenCallId(request.data);
    const title = providerFor(setup.backendMode).tokenTitle(request.data);
    try {
      const answer = await answerTokens(setup, session.documents, () => setup.manualCredentials
        ? Promise.resolve(defaultDocument('tokens', setup)) : this.backend.credentials(setup, request));
      this.timeline.record('token', title, { request, answer }, callId,
        { summary: `Answered with ${Object.keys(answer).join(', ') || 'nothing'}`, tone: 'warn' });
      return answer;
    } catch (error) {
      this.timeline.record('token', title, { request, error: error instanceof Error ? error.stack : String(error) }, callId,
        { summary: `Threw ${String(error)}`, tone: 'bad' });
      throw error;
    }
  }

  call = async (): Promise<CallHandle> => {
    if (this.inspector.getSnapshot().preparingCall) throw new Error('A call is already being prepared.');
    const epoch = ++this.callEpoch;
    this.inspector.update({ preparingCall: true });
    try {
      const session = this.session();
      const setup = { ...session.connectionSetup(), partnerId: session.getSnapshot().partnerId, channel: session.getSnapshot().channel };
      const generated = await this.backend.call(setup);
      if (epoch !== this.callEpoch) throw new Error('Call preparation cancelled.');
      const edited = session.documents.read('call', generated);
      const provider = providerFor(setup.backendMode);
      const data = { ...edited, call_id: generated.call_id, provider: provider.code,
        provider_data: { ...(isObject(generated.provider_data) ? provider.generatedCallData(generated.provider_data) : {}),
          ...(isObject(edited.provider_data) ? edited.provider_data : {}) } };
      if (typeof data.call_id !== 'string') throw new Error('The backend returned no call ID.');
      this.outgoing.set(data.call_id, { setup, data, ringMillis: this.appliedRingMillis });
      try {
        const handle = this.sdk.call(data);
        this.lastStarted = handle;
        this.inspector.update({ lastCall: { request: data, result: { context: handle.context, state: handle.state() }, at: Date.now() } });
        return handle;
      } catch (error) { this.outgoing.delete(data.call_id); throw error; }
    } finally { if (epoch === this.callEpoch) this.inspector.update({ preparingCall: false }); }
  };

  async askForPush(action: 'ring' | 'cancel', callId: string): Promise<void> {
    const outgoing = this.outgoing.get(callId);
    if (!outgoing || outgoing.data.push_wakes_callee === false) return;
    const controls = this.session().getSnapshot();
    const setup = { ...outgoing.setup, pushName: controls.pushName, pushPhoto: controls.pushPhoto, cancelReason: controls.cancelReason };
    this.pushes.send(action, setup, outgoing.data, outgoing.ringMillis);
  }

  releaseOutgoing(callId: string): void { this.outgoing.delete(callId); }
  sameAsStarted(handle: CallHandle): boolean { return this.lastStarted === handle; }
  hangupLast = async () => this.lastStarted?.hangup();
  /**
   * Plays the backend ending the call: the SDK should end it with ENDED_BY_SERVER on both phones. The backend is the
   * call's own provider's, whatever the form names by then.
   */
  endAsBackend = async (call: CallHandle) => {
    if (!this.backend.endCall) throw new Error("This backend can't end a call.");
    return this.backend.endCall(call.context.call.provider, call.callId, call.context.call.providerData);
  };

  handleLastPush = async () => {
    const data = this.pushes.lastReceived();
    return { callingPush: this.sdk.handlePush(data),
      otherPush: this.sdk.handlePush({ news: 'hello' }) };
  };

  run = async (title: string, command: () => unknown | Promise<unknown>, callId?: string): Promise<void> => {
    try {
      const result = await command();
      const output = isObject(result) && typeof result.state === 'function' ? { context: result.context, state: result.state() } : result ?? null;
      this.inspector.update({ message: `${title}: ${JSON.stringify(output) ?? 'done'}` });
      const failed = isObject(result) && (result.type === 'rejected' || result.type === 'no_data');
      this.timeline.record('command', title, { input: null, output }, callId,
        { summary: failed ? `Rejected · ${JSON.stringify(output)}` : result === undefined ? 'Done' : JSON.stringify(output), tone: failed ? 'bad' : 'good' });
    } catch (error) {
      this.inspector.update({ message: `${title}: ${String(error)}` });
      this.timeline.record('command', title, { input: null, error: error instanceof Error ? error.stack : String(error) }, callId,
        { summary: `Threw ${String(error)}`, tone: 'bad' });
    }
  };
}
