import type { LokalCalling, CallHandle, CallingEvent, ConfigurableProviders, CredentialRequest } from '@lokal-dev/react-native-calling';

import { failureText } from '../presentation/DemoStatus.ts';
import type { DemoBackend } from '../backend/DemoBackend';
import { NO_CREDENTIALS, pickedModes, type BackendMode, type DemoSettings } from '../data/DemoSettings.ts';
import { CallRouter, routingLabel, type FinishedCall } from '../backend/CallRouter.ts';
import { withBadTokens, withBadTokensFor, withProviders } from '../backend/ConnectDocuments.ts';
import { DEFAULT_CHANNEL } from '../providers/agora/LocalTokenSource.ts';
import { tokenCallId } from '../providers/agora/TokenRequests.ts';
import { defaultDocument } from '../providers/DemoDocuments.ts';
import { providerFor } from '../providers/DemoProvider.ts';
import { answerTokens } from '../providers/TokenAnswers.ts';
import { isObject, TestDocuments, type JsonObject } from '../sdk/TestDocuments.ts';
import type { DemoTimeline } from '../timeline/DemoTimeline';
import type { DemoSession } from './DemoSession';
import type { InspectorController } from './InspectorController';
import { DemoPushSimulation } from '../push/DemoPushSimulation.ts';

type CallingSdk = Pick<typeof LokalCalling, 'connect' | 'disconnect' | 'shutdown' | 'call' | 'handlePush'>;
type CallBackend = Pick<DemoBackend, 'connect' | 'credentials' | 'call'> & Partial<Pick<DemoBackend, 'endCall' | 'connectEntry'>>;
/** Another provider has no test document, so its token answer is never edited. */
const NO_EDITS = new TestDocuments();
type ConnectAttempt = { setup: DemoSettings; data: JsonObject | null };
type OutgoingCall = { setup: DemoSettings; data: JsonObject; ringMillis: number };

export class CallController {
  private readonly session: () => DemoSession;
  private readonly backend: CallBackend;
  private readonly sdk: CallingSdk;
  private readonly timeline: DemoTimeline;
  private readonly inspector: InspectorController;
  private readonly pushes: DemoPushSimulation;
  /** Told at each connect and disconnect, before anything else: the summary bar starts afresh. */
  private readonly newSession: () => void;
  private pendingConnect: ConnectAttempt | null = null;
  private appliedRingMillis = 30_000;
  private connectEpoch = 0;
  private callEpoch = 0;
  private lastStarted: CallHandle | null = null;
  private readonly outgoing = new Map<string, OutgoingCall>();
  /** The part of the backend that picks each call's provider, and makes a failed call's backup. */
  readonly router: CallRouter;
  /** The calls that connected, so a call that drops later gets no backup. */
  private readonly connectedCalls = new Set<string>();
  /** Each call's partner, so its backup calls the same one. */
  private readonly partners = new Map<string, DemoSettings['partnerId']>();
  /** The calls whose edited document named another recipient than the backend's. */
  private readonly redirected = new Set<string>();

  constructor(session: () => DemoSession, backend: CallBackend, timeline: DemoTimeline, inspector: InspectorController, sdk: CallingSdk, pushes = new DemoPushSimulation(timeline), router = new CallRouter(), newSession: () => void = () => {}) {
    this.router = router; this.newSession = newSession;
    this.session = session; this.backend = backend; this.sdk = sdk; this.timeline = timeline; this.inspector = inspector;
    this.pushes = pushes;
  }

  connect = async () => {
    this.newSession();
    const setup = this.session().getSnapshot();
    const epoch = ++this.connectEpoch;
    const attempt: ConnectAttempt = { setup, data: null };
    this.pendingConnect = attempt;
    this.inspector.update({ connecting: true });
    try {
      // The demo's own data, maybe edited: always applied, even when connected already.
      const result = await this.sdk.connect({ forceFetchConfig: true });
      // Any picked provider online makes a session: a phone signed in to one of two still reaches the lobby.
      const online = pickedModes(setup).some((mode) => {
        const outcome = result.type === 'applied' ? result.providers[providerFor(mode).code]?.type : undefined;
        return outcome === 'online' || outcome === 'after_call';
      });
      if (epoch === this.connectEpoch && online) {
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
    this.newSession();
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
    const set = this.pendingConnect?.setup ?? session.getSnapshot();
    const modes = [set.backendMode, ...pickedModes(set), session.connectionSetup().backendMode, ...pickedModes(session.connectionSetup())];
    return [...new Set(modes.map((mode) => providerFor(mode).code))];
  }
  cancelPreparation = (): void => { this.callEpoch++; this.inspector.update({ preparingCall: false }); };

  async connectData(providers: ConfigurableProviders): Promise<JsonObject> {
    const session = this.session();
    const attempt = this.pendingConnect;
    // The step mode and the samples are test switches: the latest choice applies, even to the connected user's data.
    const setup = { ...(attempt?.setup ?? session.connectionSetup()), stepMode: session.getSnapshot().stepMode, uploadSamples: session.getSnapshot().uploadSamples };
    this.inspector.update({ connectRequests: this.inspector.getSnapshot().connectRequests + 1 });
    const fallback = setup.manualCredentials || (this.pendingConnect !== null && providerFor(setup.backendMode).loginToken(setup) !== '')
      ? defaultDocument('connect', setup)
      : await this.backend.connect(setup);
    let data = session.documents.read('connect', fallback);
    // The document is the provider on screen's. Every other picked one signs in with tokens the backend makes.
    const entries: JsonObject[] = [];
    for (const mode of pickedModes(setup).filter((each) => each !== setup.backendMode)) {
      if (!this.backend.connectEntry) break;
      try { entries.push(await this.backend.connectEntry(setup, mode)); }
      catch (error) { this.inspector.update({ message: `Couldn't get ${providerFor(mode).name} credentials: ${error instanceof Error ? error.message : String(error)}`, messageIsError: true }); }
    }
    data = withProviders(data, entries);
    for (const mode of session.getSnapshot().badTokens) data = withBadTokensFor(data, providerFor(mode).code, providerFor(mode).invalidTokenAnswer);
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
    // The asked user's setups come first: another user's connected setup never answers for a user who is connecting.
    // Among them, a setup whose provider on screen is the asked one comes first: its form and token document answer.
    // Else a setup that signs in to the asked provider as well, which gets tokens the backend makes.
    const asked = [pending, connected].filter((each): each is DemoSettings => each !== undefined && String(each.userId) === String(request.data.user_id));
    const candidates = asked.length > 0 ? asked : [connected];
    const modeIn = (setup: DemoSettings) => pickedModes(setup).find((mode) => providerFor(mode).code === request.provider);
    const own = candidates.find((setup) => providerFor(setup.backendMode).code === request.provider);
    const identity = own ?? candidates.find((setup) => modeIn(setup) !== undefined) ?? null;
    const mode = own ? own.backendMode : identity ? modeIn(identity) : undefined;
    this.inspector.update({ credentialRequests: this.inspector.getSnapshot().credentialRequests + 1,
      lastCredentialRequest: JSON.stringify(request, null, 2) });
    if (!identity || !mode) {
      const error = new Error(`This token request is for ${request.provider}, which this phone isn't set up for.`);
      this.timeline.record('token', 'token request', { request, error: error.stack }, tokenCallId(request.data),
        { summary: `Threw ${String(error)}`, tone: 'bad' });
      throw error;
    }
    const controls = session.getSnapshot();
    const setup: DemoSettings = { ...identity, ...(own ? {} : { ...NO_CREDENTIALS, manualCredentials: false, channel: DEFAULT_CHANNEL }), backendMode: mode,
      tokenAnswer: controls.tokenAnswer, lifetime: controls.renewalLifetime ?? identity.lifetime };
    const callId = tokenCallId(request.data);
    const title = providerFor(setup.backendMode).tokenTitle(request.data);
    try {
      // The backend's bad-token switch for this provider wins over every other answer.
      const answer = controls.badTokens.includes(mode) ? providerFor(mode).invalidTokenAnswer
        : await answerTokens(setup, own ? session.documents : NO_EDITS, () => setup.manualCredentials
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

  /**
   * Calls the partner. `target` is a provider, as a backend that picked it for this call would name it, or 'split'
   * for the backend's own A/B pick. With none, the call uses the provider on screen.
   */
  call = async (target?: BackendMode | 'split'): Promise<CallHandle> => {
    if (this.inspector.getSnapshot().preparingCall) throw new Error('A call is already being prepared.');
    const session = this.session();
    this.router.routing = target === 'split' ? { type: 'split', agoraPercent: session.getSnapshot().splitPercent }
      : { type: 'only', provider: providerFor(target ?? session.connectionSetup().backendMode).code };
    // The backend picks the provider for each call; the app only passes its answer on.
    const code = this.router.route();
    const mode = (['agora', 'stream'] as const).find((each) => providerFor(each).code === code);
    if (!mode) throw new Error(`The test app has no ${code} provider.`);
    if (target === 'split') this.timeline.record('backend', 'provider for the call', { routing: this.router.routing, picked: code }, undefined,
      { summary: `${routingLabel(this.router.routing)} · picked ${code}`, tone: 'info' });
    return this.makeCall(mode, false);
  };

  /**
   * Makes a call on `mode` for the connected user. The provider on screen uses the form's setup and the call document,
   * edits included. Another provider uses its own data for the same user, as the backend makes it. `partner` is the
   * failed call's, for a backup. With none, the call is to the partner on screen.
   */
  private async makeCall(mode: BackendMode, isBackup: boolean, partner?: DemoSettings['partnerId']): Promise<CallHandle> {
    const epoch = ++this.callEpoch;
    this.inspector.update({ preparingCall: true });
    try {
      const session = this.session();
      const connected = session.connectionSetup();
      const own = mode === connected.backendMode;
      const setup: DemoSettings = { ...connected, partnerId: partner ?? session.getSnapshot().partnerId,
        ...(own ? { channel: session.getSnapshot().channel } : { ...NO_CREDENTIALS, manualCredentials: false, channel: DEFAULT_CHANNEL, backendMode: mode }) };
      const generated = await this.backend.call(setup);
      if (epoch !== this.callEpoch) throw new Error('Call preparation cancelled.');
      const edited = own ? session.documents.read('call', generated) : generated;
      const provider = providerFor(mode);
      const made = { ...(isObject(generated.provider_data) ? provider.generatedCallData(generated.provider_data) : {}),
        ...(isObject(edited.provider_data) ? edited.provider_data : {}) };
      // The call ID and the provider come from the backend: an edited document can't replace them, or the backup call would lose track of this one.
      const data = { ...edited, call_id: generated.call_id, provider: provider.code,
        provider_data: session.getSnapshot().badTokens.includes(mode) ? withBadTokens(made, provider.invalidTokenAnswer) : made };
      if (typeof data.call_id !== 'string') throw new Error('The backend returned no call ID.');
      this.router.made(data.call_id, provider.code, isBackup);
      this.outgoing.set(data.call_id, { setup, data, ringMillis: this.appliedRingMillis });
      // An edited document can call someone else. The demo can't tell who, so that call gets no backup.
      const recipient = (document: JsonObject) => JSON.stringify(isObject(document.provider_data) ? document.provider_data.peer_id : undefined);
      if (recipient(edited) === recipient(generated)) this.partners.set(data.call_id, setup.partnerId);
      else this.redirected.add(data.call_id);
      try {
        const handle = this.sdk.call(data);
        this.lastStarted = handle;
        this.inspector.update({ lastCall: { request: data, result: { context: handle.context, state: handle.state() }, at: Date.now() } });
        return handle;
      } catch (error) { this.outgoing.delete(data.call_id); this.partners.delete(data.call_id); this.redirected.delete(data.call_id); throw error; }
    } finally { if (epoch === this.callEpoch) this.inspector.update({ preparingCall: false }); }
  }

  /**
   * Plays the backend's backup: when a call it made fails on its provider before connecting, it makes a new call,
   * with a new call ID, on the other provider. The SDK never does this itself. The failed call's cancel push has
   * already been asked for by now, so the other phone stops ringing the old call.
   */
  onEvent(event: CallingEvent): void {
    const callId = event.handle.callId;
    if (event.type === 'call_connected') { this.connectedCalls.add(callId); return; }
    if (event.type !== 'call_ended' && event.type !== 'call_failed') return;
    const partner = this.partners.get(callId);
    this.partners.delete(callId);
    const redirected = this.redirected.delete(callId);
    const finished: FinishedCall = { callId, connected: this.connectedCalls.delete(callId),
      status: event.type === 'call_ended' ? { type: 'ended', reason: event.reason } : { type: 'failed', error: event.error } };
    const session = this.session();
    this.router.backup = session.getSnapshot().backup;
    // A backup needs a second picked provider to call on.
    const picked = pickedModes(session.connectionSetup());
    if (picked.length < 2) return;
    const code = this.router.backupFor(finished);
    const mode = picked.find((each) => providerFor(each).code === code);
    if (!code || !mode) return;
    // The tester has started another call by now. A backup would cancel it, so that call goes on and this one gets none.
    if (this.inspector.getSnapshot().preparingCall) {
      this.timeline.record('backend', 'backup call', { failed: callId, skipped: 'another call is being prepared' }, callId,
        { summary: `${callId} failed; no backup, as another call is being prepared`, tone: 'warn' });
      return;
    }
    if (redirected) {
      this.timeline.record('backend', 'backup call', { failed: callId, skipped: 'the call document named another recipient' }, callId,
        { summary: `${callId} failed; no backup, as its call document named another recipient`, tone: 'warn' });
      return;
    }
    const failedOn = event.handle.context.call.provider;
    this.timeline.record('backend', 'backup call', { failed: callId, failedOn, callingOn: code }, callId,
      { summary: `${callId} failed on ${failedOn}; calling again on ${code}`, tone: 'good' });
    void this.makeCall(mode, true, partner).then((handle) => {
      this.inspector.update({ message: `The call failed on ${failedOn}. The backend called again on ${code}.`, messageIsError: false });
      this.timeline.record('command', 'call()', { input: null, output: { context: handle.context, state: handle.state() } }, handle.callId,
        { summary: `Backup call on ${code}`, tone: 'good' });
    }, (error) => {
      this.inspector.update({ message: failureText('The backup call', error), messageIsError: true });
      this.timeline.record('command', 'call()', { input: null, error: error instanceof Error ? error.stack : String(error) }, undefined,
        { summary: `Threw ${String(error)}`, tone: 'bad' });
    });
  }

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
      const failed = isObject(result) && (result.type === 'rejected' || result.type === 'no_data');
      // A rejection also shows as the status line, as an error.
      const why = isObject(result) && result.type === 'rejected' && isObject(result.error) && typeof result.error.message === 'string' ? result.error.message : null;
      this.inspector.update(why === null ? { message: '', messageIsError: false } : { message: why, messageIsError: true });
      this.timeline.record('command', title, { input: null, output }, callId,
        { summary: failed ? `Rejected · ${JSON.stringify(output)}` : result === undefined ? 'Done' : JSON.stringify(output), tone: failed ? 'bad' : 'good' });
    } catch (error) {
      this.inspector.update({ message: failureText(title, error), messageIsError: true });
      this.timeline.record('command', title, { input: null, error: error instanceof Error ? error.stack : String(error) }, callId,
        { summary: `Threw ${String(error)}`, tone: 'bad' });
    }
  };
}
