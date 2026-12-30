import { LokalCalling, type CallHandle, type CallState, type CallStepHandler, type CallSummaryUploader } from '@lokal-dev/react-native-calling';
import { LokalCore, LokalLogger } from '@lokal-dev/react-native-core';
import { AppState, Platform } from 'react-native';
import { requireNativeModule } from 'expo';

import { DemoBackend } from '../backend/DemoBackend';
import { CallController } from '../controller/CallController';
import { DemoSession } from '../controller/DemoSession';
import { InspectorController } from '../controller/InspectorController';
import { SummaryStore } from '../controller/SummaryStore';
import { summaryHead } from '../presentation/SummaryGuide';
import { providerOfCode } from '../providers/DemoProvider';
import { loadDemo, saveDemo } from '../storage/DemoStorage';
import { isVendorTag, logTitle, nonFatalTitle, taggedMessage, DemoTimeline } from '../timeline/DemoTimeline';
import { SetupController } from '../controller/SetupController';
import { PermissionController } from '../controller/PermissionController';
import { GameSoundController, type GameSoundPlayer } from '../controller/GameSoundController';
import { localAgoraConfig } from '../providers/agora/LocalAgoraConfig.generated';
import { issueToken } from '../providers/agora/LocalTokenSource';
import { localStreamConfig } from '../providers/stream/LocalStreamConfig.generated';
import { issueStreamServerToken, issueStreamToken } from '../providers/stream/StreamTokens';
import { DemoPushSimulation } from '../push/DemoPushSimulation';
import { answerStep } from './StepCheck';
import { answerUpload, UploadTries } from './SummaryUploads';

export const timeline = new DemoTimeline();
export const inspector = new InspectorController();
export const summaries = new SummaryStore();
export const uploadTries = new UploadTries();
export const backend = new DemoBackend(timeline, { appId: localAgoraConfig.appId,
  token: (userId, channel, lifetimeSeconds) => issueToken({ ...localAgoraConfig, userId, channel, lifetimeSeconds }).token,
  stream: { apiKey: localStreamConfig.apiKey,
    token: (userId, lifetimeSeconds) => issueStreamToken({ ...localStreamConfig, userId, lifetimeSeconds }),
    serverToken: () => issueStreamServerToken(localStreamConfig) } });
export const pushes = new DemoPushSimulation(timeline, { received: () =>
  requireNativeModule<{ lastPush(): Record<string, string> | null }>('SimulatedPush').lastPush() });
export let demoSession = new DemoSession(Platform.OS === 'android' ? '1001' : '1002');
export const callController = new CallController(() => demoSession, backend, timeline, inspector, LokalCalling, pushes, undefined, summaries.newSession);
export const setupController = new SetupController(() => demoSession, backend);
export const permissions = new PermissionController(timeline);
export const gameSound = new GameSoundController(timeline, () => requireNativeModule<GameSoundPlayer>('GameSound'));

export function time(): string { return new Date().toTimeString().slice(0, 8); }
export function log(text: string): void { console.log(`[${Platform.OS}] ${text}`); }

// Providers and event recording are installed before a screen mounts, including a headless push start.
export const demoReady = loadDemo().then((saved) => {
  demoSession = new DemoSession(Platform.OS === 'android' ? '1001' : '1002', saved);
}).catch((error) => {
  timeline.record('error', 'Load saved demo', String(error));
}).then(() => {
  setupController.restore();
  demoSession.subscribe(() => { void saveDemo(demoSession.saved()).catch((error) => timeline.record('error', 'Save demo', String(error))); });
  applyStepHandler();
  demoSession.subscribe(applyStepHandler);
  applySummaryUploader();
  demoSession.subscribe(applySummaryUploader);
});

// The call step handler, as the test switches say. Set or removed at every start, so the phone never waits for a
// handler the app no longer has.
const stepHandler: CallStepHandler = async (step) => {
  const callId = step.call.callId;
  timeline.record('backend', `call step ${step.kind}`, step, callId, { summary: step.kind === 'ACCEPT'
    ? `Checking the accept: ${demoSession.getSnapshot().stepReply} after ${demoSession.getSnapshot().stepDelaySeconds} s` : 'Noted', tone: 'info' });
  try {
    const answer = await answerStep(step, demoSession.getSnapshot());
    timeline.record('answer', `call step ${step.kind}`, { answer }, callId, { summary: `Answered ${answer}`, tone: answer === 'go' ? 'good' : 'warn' });
    return answer;
  } catch (error) {
    timeline.record('answer', `call step ${step.kind}`, { error: String(error) }, callId, { summary: `Threw ${String(error)}`, tone: 'bad' });
    throw error;
  }
};
let stepHandlerSet: boolean | null = null;
function applyStepHandler(): void {
  const wanted = demoSession.getSnapshot().stepHandler;
  if (wanted === stepHandlerSet) return;
  stepHandlerSet = wanted;
  LokalCalling.setCallStepHandler(wanted ? stepHandler : null);
  timeline.record('command', 'setCallStepHandler', { set: wanted }, undefined, { summary: wanted ? 'Handler set' : 'Handler removed', tone: 'neutral' });
}

// The call summary uploader, as the test switches say. The demo has no backend, so it sends nothing: it answers as
// chosen, and shows each try in the timeline and the Inspector.
const summaryUploader: CallSummaryUploader = async (summary) => {
  const made = uploadTries.add(summary, demoSession.getSnapshot().uploadReply);
  timeline.record('answer', 'call summary upload', made, made.callId, { summary: `${made.reply}, user_id=${made.userId}, ${made.samples}`, tone: made.reply === 'sent' ? 'good' : 'warn' });
  return answerUpload(made.reply);
};
let summaryUploaderSet: boolean | null = null;
function applySummaryUploader(): void {
  const wanted = demoSession.getSnapshot().summaryUploader;
  if (wanted === summaryUploaderSet) return;
  summaryUploaderSet = wanted;
  LokalCalling.setCallSummaryUploader(wanted ? summaryUploader : null);
  timeline.record('command', 'setCallSummaryUploader', { set: wanted }, undefined, { summary: wanted ? 'Uploader set' : 'Uploader removed', tone: 'neutral' });
}

const sdkLogger = LokalLogger.create();
sdkLogger.onDebug(({ tag, message }) => recordLog('d', tag, message));
sdkLogger.onInfo(({ tag, message }) => recordLog('i', tag, message));
sdkLogger.onWarn(({ tag, message }) => recordLog('w', tag, message));
sdkLogger.onError((entry) => recordLog('e', entry.tag, entry.message, entry));
sdkLogger.onNonFatal((entry) => recordLog('nonFatal', null, entry.message, entry, nonFatalTitle(entry.extras.event)));
LokalCore.setLogger(sdkLogger);

/**
 * Every level is kept. A line's tag comes first, as `<tag>`. Stream's own lines go to their own list. A plain line
 * has no data, so its entry offers no "Show raw": the message is all of it. An error keeps its details.
 */
function recordLog(level: Parameters<typeof logTitle>[0], tag: string | null, text: string, details?: unknown, title = logTitle(level)): void {
  const message = taggedMessage(tag, text);
  log(`SDK ${level}: ${message}${details ? ` ${JSON.stringify(details)}` : ''}`);
  const callId = /callId=([^,\s]+)/.exec(message)?.[1];
  timeline.record('log', title, details, callId, { summary: message,
    tone: level === 'e' || level === 'nonFatal' ? 'bad' : level === 'w' ? 'warn' : 'neutral', vendor: isVendorTag(tag) });
}

// What the backend sent the app over the provider's connection, shown as it came.
LokalCalling.addBackendMessageListener((message) => {
  log(`backend message: ${JSON.stringify(message)}`);
  timeline.record('answer', 'backend message', message, undefined, { summary: JSON.stringify(message.body), tone: 'good' });
});

// One summary per finished call. At the top level, as a summary isn't kept for a later listener. The log line is
// the whole JSON, so two phones' summaries of one call can be compared.
LokalCalling.addCallSummaryListener((summary) => {
  summaries.show(summary);
  log(`Call summary ${JSON.stringify(summary)}`);
  const head = summaryHead(summary, providerOfCode(summary.provider)?.name ?? summary.provider);
  timeline.record('event', 'call summary', summary, summary.call_id, { summary: `${head.title} · ${head.subtitle}`, tone: summary.error ? 'bad' : 'good' });
});

LokalCalling.setConnectRequestProvider(async (providers) => { await demoReady; return callController.connectData(providers); });
LokalCalling.setCredentialProvider(async (request) => { await demoReady; return callController.credentials(request); });

// Keep recording even when a push starts JS without mounting a screen.
let trackedCall: CallHandle | null = null;
let stopState: (() => void) | undefined;
let stopCaller: (() => void) | undefined;
function trackCall(call: CallHandle | null): void {
  if (call === trackedCall) return;
  stopState?.(); stopCaller?.(); trackedCall = call;
  if (!call) return;
  // Every call the app sees, by the current call or by an event, so the summary bar knows one from before a disconnect.
  summaries.saw(call.callId);
  let previous = '';
  const record = (state: CallState) => {
    const key = JSON.stringify(state);
    if (key === previous) return;
    previous = key;
    timeline.record('state', 'currentCall.state', state, call.callId);
  };
  record(call.state());
  stopState = call.addStateListener(record).remove;
  stopCaller = call.addCallerListener((caller) => timeline.record('state', 'currentCall.caller', caller, call.callId)).remove;
}
trackCall(LokalCalling.currentCall());
LokalCalling.addCurrentCallListener(trackCall);
timeline.record('state', 'connections', LokalCalling.connections());
LokalCalling.addConnectionsListener((connections) => timeline.record('state', 'connections', connections));
timeline.record('state', 'providerStatus()', LokalCalling.providerStatus());

const notConnected = new Set<string>();
LokalCalling.addEventListener((event) => {
  const callId = event.handle.callId;
  const { handle, ...details } = event;
  trackCall(handle);
  if (event.type === 'call_failed' && event.error.code === 'PERMISSION_REQUIRED') permissions.showBlocked();
  timeline.record('event', event.type, { ...details, context: handle.context, state: handle.state(),
    sameHandleAsCall: callController.sameAsStarted(handle) }, callId);
  log(`event: ${event.type} ${callId} ${JSON.stringify(details)}`);
  if (event.type === 'outgoing_call') {
    notConnected.add(callId);
    void callController.askForPush('ring', callId).catch((error) => timeline.record('error', 'Ring push', String(error), callId));
  } else if (event.type === 'call_connected') {
    notConnected.delete(callId);
    callController.releaseOutgoing(callId);
  } else if (event.type === 'call_ended' || event.type === 'call_failed') {
    if (notConnected.delete(callId)) {
      void callController.askForPush('cancel', callId).catch((error) => timeline.record('error', 'Cancel push', String(error), callId))
        .finally(() => callController.releaseOutgoing(callId));
    } else callController.releaseOutgoing(callId);
  }
  // After the cancel push is asked for: the backend may now call again on the other provider.
  callController.onEvent(event);
});

log(`JS started at ${time()}, app ${AppState.currentState}`);
