import { useEffect, useState, useSyncExternalStore } from 'react';
import { ScrollView, Text, View } from 'react-native';
import { LokalCalling } from '@lokal-dev/react-native-calling';
import { callController, demoSession, gameSound, permissions, timeline, uploadTries } from '../../sdk/CallingSetup';
import { settingsReadout } from '../../presentation/HeaderText';
import { useDemo } from '../CallingDemoContext';
import { ActionButton, Card, Choice, Heading, ToggleRow } from '../components/DemoControls';
import { LifetimeChips } from '../components/LifetimeChips';
import { BACKEND_MODES, SAMPLE_LIMITS, STEP_DELAYS, STEP_MODES, STEP_REPLIES, UPLOAD_REPLIES } from '../../data/DemoSettings';
import { colors, layout } from '../theme/DemoTheme';

import { ValueCard } from './ValueCard';
export function StatePanel() {
  const vm = useDemo();
  const [providerStatus, setProviderStatus] = useState(LokalCalling.providerStatus);
  const [providerStatusJson, setProviderStatusJson] = useState(LokalCalling.providerStatusJson);
  const tries = useSyncExternalStore(uploadTries.subscribe, uploadTries.getSnapshot);
  useEffect(() => { void permissions.refresh(); }, []);
  return <ScrollView contentContainerStyle={layout.page} keyboardShouldPersistTaps="handled">
    {vm.providers.map((row) => <ValueCard key={row.code} title={`connections[${row.code}]`} detail="Login state and the reason for a failure." value={vm.connections[row.code] ?? null} />)}
    <ValueCard title="currentCall.state" detail="Phase or outcome, microphone, audio route, the other phone, hold and the connection time. It changes only when something happens." value={vm.call ? vm.actualState : null} />
    <ValueCard title="currentCall.context" detail="Call identity, provider data, direction and metadata." value={vm.call?.context ?? null} />
    <ValueCard title="currentCall.caller" detail="The ring push’s name and photo come before the invitation’s." value={vm.caller} />
    <ValueCard title="LokalCalling.connect()" detail="The exact connect document and the SDK’s result." value={vm.inspection.lastConnect?.result} input={vm.inspection.lastConnect?.request} at={vm.inspection.lastConnect?.at} empty="Not connected yet." />
    <ValueCard title="LokalCalling.call()" detail="The last outgoing call request and its returned handle." value={vm.inspection.lastCall?.result} input={vm.inspection.lastCall?.request} at={vm.inspection.lastCall?.at} empty="No outgoing call yet." />
    <ValueCard title="configurableProviders()" detail="Provider modules included in this app, connected or not." value={LokalCalling.configurableProviders()} />
    <ValueCard title="configurableProvidersJson()" detail="The same list as the backend reads it. Sent when asking for connect data." value={LokalCalling.configurableProvidersJson()} />
    <ValueCard title="providerStatus()" detail="Available providers are connected. Unavailable providers say why." value={providerStatus}>
      <ActionButton label="Refresh provider status" secondary onPress={() => { setProviderStatus(LokalCalling.providerStatus()); setProviderStatusJson(LokalCalling.providerStatusJson()); }} /></ValueCard>
    <ValueCard title="providerStatusJson()" detail="The status as the backend reads it. Send this when starting a call." value={providerStatusJson} />
    {/* One value a line, as the Compose demo reads them out. The last four are settings only this app has. */}
    <ValueCard title="Permissions and settings" detail="Lokal Core's permission states, and the app-wide speaker choice. DENIED: it's off, and a request takes its next step, the dialog or a settings page. UNAVAILABLE: the app's build isn't set up for it. canRingInBackground false: notifications or the Incoming calls channel are off. gameSound: a game's music, looping, to hear how a call meets it." value={settingsReadout({
      microphone: vm.permission.microphone, notifications: vm.permission.notifications, fullScreen: vm.permission.fullScreen,
      startOnSpeaker: vm.permission.startOnSpeaker, canRingInBackground: vm.permission.backgroundRing, gameSound: vm.gameSoundPlaying ? 'playing' : 'off',
      foregroundRingingEnabled: vm.permission.foregroundRingingEnabled, endCallWhenAppClosed: vm.permission.endCallWhenAppClosed,
      showHangUpInNotification: vm.permission.showHangUpInNotification, ringtone: vm.permission.ringtone,
    })}>
      <ActionButton label="Ask for mic" secondary onPress={() => { void vm.run('LokalCore.requestPermission(MICROPHONE)', permissions.askMicrophone); }} />
      <ActionButton label="Ask twice (D8)" secondary onPress={() => { void vm.run('request microphone twice', permissions.askTwice); }} />
      <ActionButton label="Ask notifications" secondary onPress={() => { void vm.run('LokalCore.requestPermission(NOTIFICATIONS)', permissions.askNotifications); }} />
      <ActionButton label="Full screen settings" secondary onPress={() => { void vm.run('LokalCore.requestPermission(FULL_SCREEN)', permissions.askFullScreen); }} />
      <ActionButton label="Open mic settings" secondary onPress={() => { void vm.run('LokalCore.requestPermission(MICROPHONE) settings', permissions.openMicrophoneSettings); }} />
      {/* A game's own sound, looping, to hear how a call meets it. */}
      <ActionButton label={vm.gameSoundPlaying ? 'Stop game sound' : 'Play game sound'} secondary onPress={() => { void gameSound.set(!vm.gameSoundPlaying); }} />
      <ToggleRow label="Start calls on the speaker" value={vm.permission.startOnSpeaker} onChange={permissions.setSpeaker} />
      <ToggleRow label="Ring while app is open" value={vm.permission.foregroundRingingEnabled} onChange={permissions.setForegroundRinging} />
      <ToggleRow label="Hang up when the app is closed" value={vm.permission.endCallWhenAppClosed} onChange={permissions.setEndCallWhenAppClosed} />
      <ToggleRow label="Hang up in the call notification" value={vm.permission.showHangUpInNotification} onChange={permissions.setHangUpInNotification} />
    <ToggleRow label="Ring with a test sound" value={vm.permission.ringtone !== null} onChange={permissions.setTestRingtone} />
      <ActionButton label="Shut down SDK (E10)" secondary onPress={() => { void gameSound.set(false); void vm.run('shutdown()', callController.shutdown); }} />
      <ActionButton label="Disconnect (in a call)" secondary onPress={() => { void vm.run('disconnect()', callController.disconnect); }} />
    </ValueCard>
    <Card><Heading title="Token answers" detail="Applies from the next renewal or audio-token request." />
      <View style={layout.wrap}>{([['fresh', 'Fresh tokens'], ['nothing', 'No tokens'], ['invalid', 'Invalid token'], ['error', 'Error']] as const).map(([mode, label]) =>
        <Choice key={mode} label={label} selected={vm.setup.tokenAnswer === mode} onPress={() => demoSession.update({ tokenAnswer: mode })} />)}</View>
      <Text style={layout.body}>Fresh tokens last</Text><LifetimeChips same surface={colors.white} value={vm.setup.renewalLifetime} onChange={(renewalLifetime) => demoSession.update({ renewalLifetime })} />
    </Card>
    <Card><Heading title="Backend switches" detail="Each one makes a job of the demo's backend fail, to test what the app shows. A refused token applies from the next connect, call or token request." />
      {BACKEND_MODES.map(([mode, name]) => <ToggleRow key={mode} label={`${name} gets a refused token`} value={vm.setup.badTokens.includes(mode)}
        onChange={(on) => { demoSession.update({ badTokens: on ? [...vm.setup.badTokens.filter((each) => each !== mode), mode] : vm.setup.badTokens.filter((each) => each !== mode) });
          timeline.record('backend', 'backend switch', { key: `bad_token:${mode}`, on }, undefined, { summary: `bad_token:${mode} = ${on}`, tone: 'good' }); }} />)}
    </Card>
    <Card><Heading title="Accept check" detail="The app's call step handler, and the backend's call_step_mode. Parallel: the call is answered at once and checked alongside. Sequential: it's answered only after go." />
      <ToggleRow label="Set a call step handler" value={vm.setup.stepHandler} onChange={(stepHandler) => demoSession.update({ stepHandler })} />
      <Text style={layout.body}>Backend's call_step_mode (applies from the next connect)</Text><View style={layout.wrap}>{STEP_MODES.map((stepMode) =>
        <Choice key={stepMode} label={stepMode} selected={vm.setup.stepMode === stepMode} onPress={() => demoSession.update({ stepMode })} />)}</View>
      <ActionButton label="Reconnect to apply the mode" secondary onPress={() => { void vm.run('connect()', callController.connect); }} />
      <Text style={layout.body}>An accept is answered</Text><View style={layout.wrap}>{STEP_REPLIES.map((stepReply) =>
        <Choice key={stepReply} label={stepReply} selected={vm.setup.stepReply === stepReply} onPress={() => demoSession.update({ stepReply })} />)}</View>
      <Text style={layout.body}>After (the SDK waits 10 s at most)</Text><View style={layout.wrap}>{STEP_DELAYS.map((stepDelaySeconds) =>
        <Choice key={stepDelaySeconds} label={`${stepDelaySeconds} s`} selected={vm.setup.stepDelaySeconds === stepDelaySeconds} onPress={() => demoSession.update({ stepDelaySeconds })} />)}</View>
    </Card>
    <Card><Heading title="Call summary upload" detail="The app's call summary uploader. The SDK keeps each finished call's summary and gives it to the uploader until it is sent: after each call, after a connect, and when the uploader is set. The demo has no backend, so it answers as chosen here." />
      <ToggleRow label="Set a call summary uploader" value={vm.setup.summaryUploader} onChange={(summaryUploader) => demoSession.update({ summaryUploader })} />
      <Text style={layout.body}>Backend's call_summary_max_samples (applies from the next connect; saved connect data keeps its own value until it is reset)</Text><View style={layout.wrap}>{SAMPLE_LIMITS.map((uploadSamples) =>
        <Choice key={uploadSamples} label={uploadSamples === 0 ? 'none' : `${uploadSamples}`} selected={vm.setup.uploadSamples === uploadSamples} onPress={() => demoSession.update({ uploadSamples })} />)}</View>
      <Text style={layout.body}>An upload is answered</Text><View style={layout.wrap}>{UPLOAD_REPLIES.map((uploadReply) =>
        <Choice key={uploadReply} label={uploadReply.replace('_', ' ')} selected={vm.setup.uploadReply === uploadReply} onPress={() => demoSession.update({ uploadReply })} />)}</View>
      <Text style={layout.body}>Latest tries, newest first</Text>
      {tries.length === 0 ? <Text style={layout.body}>None yet</Text> : tries.map((made, index) =>
        <Text key={`${made.callId}-${index}`} style={layout.body}>{`${made.reply.replace('_', ' ')} · call ${made.callId} · user_id ${made.userId ?? 'none'} · ${made.samples}`}</Text>)}
    </Card>
    <Card><Heading title="Pushes" detail="Choose what this phone’s ring and cancel pushes tell the other phone." />
      <ToggleRow label="Ring push names the caller" value={vm.setup.pushName} onChange={(pushName) => demoSession.update({ pushName })} />
      <ToggleRow label="Ring push sends a photo" value={vm.setup.pushPhoto} onChange={(pushPhoto) => demoSession.update({ pushPhoto })} />
      <Text style={layout.body}>Cancel push says</Text><View style={layout.wrap}>{([['cancelled', 'Cancelled'], ['answered_elsewhere', 'Someone else answered'], ['no_answer', 'No answer']] as const).map(([cancelReason, label]) =>
        <Choice key={cancelReason} label={label} selected={vm.setup.cancelReason === cancelReason} onPress={() => demoSession.update({ cancelReason })} />)}</View>
      <ActionButton label="Handle my last push in JS" secondary onPress={() => { void vm.run('handlePush()', callController.handleLastPush); }} />
      <ActionButton label="Hang up my last call() handle" secondary onPress={() => { void vm.run('hangup last handle', callController.hangupLast); }} />
    </Card>
    <ValueCard title="Credential requests" detail={`${vm.inspection.credentialRequests} requests; ${vm.inspection.connectRequests} connect requests.`}
      value={vm.inspection.lastCredentialRequest || null} />
  </ScrollView>;
}
