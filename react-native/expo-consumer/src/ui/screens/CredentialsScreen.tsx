import { Text, View } from 'react-native';
import { callController, permissions, setupController } from '../../sdk/CallingSetup';
import { useDemo } from '../CallingDemoContext';
import { ActionButton, Badge, Card, Field, Heading, ToggleRow } from '../components/DemoControls';
import { LifetimeChips } from '../components/LifetimeChips';
import { layout } from '../theme/DemoTheme';

export function CredentialsScreen() {
  const vm = useDemo();
  const strict = vm.setup.backendMode === 'agora-strict';
  const problem = setupController.problem();
  return <View style={layout.page}><Text style={layout.muted}>{strict ? 'The demo creates this user locally, issues a session token and makes a new room for each call.' : 'This demo generates fresh Agora tokens on the phone. You can also enter them by hand.'}</Text>
    <Card><Heading title="Backend steps" detail="What the host app’s backend does for this user." />
      {vm.preparation.steps.map((step) => <View key={step.kind} style={layout.row}><View style={layout.grow}>
        <Text style={layout.body}>{step.title}</Text><Text style={step.state === 'failed' ? layout.error : layout.muted}>{step.detail}</Text></View>
        {step.state === 'needed' ? <ActionButton label="Create" secondary compact onPress={() => { void setupController.createUser(vm.setup.userId); }} />
          : step.state === 'failed' ? <ActionButton label="Retry" secondary compact onPress={() => { void setupController.retry(); }} />
            : <Badge label={step.state} tone={step.state === 'done' ? 'good' : 'neutral'} />}</View>)}
      {vm.preparation.steps.length === 0 ? <ActionButton label="Get credentials" secondary onPress={() => { void setupController.prepare(); }} /> : null}
    </Card>
    <Text style={layout.muted}>A new room is created automatically for each call. Choose your partner after connecting.</Text>
    {!strict ? <ToggleRow label="Enter tokens manually" value={vm.setup.manualCredentials} onChange={setupController.setManual} /> : null}
    {vm.setup.manualCredentials ? <Field label="App ID" value={vm.setup.appId} onChangeText={(value) => setupController.edit('appId', value.trim())} /> : null}
    <Field label={strict ? 'Session token' : 'Signaling token (RTM)'} value={vm.setup.rtmToken} multiline editable={vm.setup.manualCredentials}
      onChangeText={(value) => setupController.edit('rtmToken', value.trim())} />
    {vm.setup.manualCredentials ? <><Field label="Audio token (RTC)" value={vm.setup.rtcToken} multiline onChangeText={(value) => setupController.edit('rtcToken', value.trim())} />
      <Field label="Channel" value={vm.setup.channel} onChangeText={(value) => setupController.edit('channel', value.trim())} />
      <Text style={layout.muted}>Calls use this channel. Leave it empty to get a new room for each call.</Text></> : null}
    {!strict && !vm.setup.manualCredentials ? <><Text style={layout.body}>Token lasts</Text>
      <LifetimeChips value={vm.setup.lifetime} onChange={(value) => { if (value !== null) setupController.setLifetime(value); }} /></> : null}
    <ActionButton label="Refresh token" secondary onPress={() => { void setupController.refresh(); }} />
    <ToggleRow label="Start calls on the speaker" value={vm.permission.startOnSpeaker} onChange={permissions.setSpeaker} />
    <ToggleRow label="Ring while app is open" value={vm.permission.foregroundRingingEnabled} onChange={permissions.setForegroundRinging} />
    <ToggleRow label="Hang up when the app is closed" value={vm.permission.endCallWhenAppClosed} onChange={permissions.setEndCallWhenAppClosed} />
    <ToggleRow label="Hang up in the call notification" value={vm.permission.showHangUpInNotification} onChange={permissions.setHangUpInNotification} />
    <ToggleRow label="Ring with a test sound" value={vm.permission.ringtone !== null} onChange={permissions.setTestRingtone}
      detail="Off: the phone’s ringtone. On: the notification sound on Android, test_ring.caf on iPhone." />
    {problem ? <Text style={layout.error}>{problem}</Text> : null}
    <ActionButton label="Connect device" disabled={problem !== null || vm.inspection.connecting}
      onPress={() => { void vm.run('connect()', callController.connect); }} />
    <Text style={layout.muted}>Open the Inspector’s Test data tab to edit the exact JSON passed to connect, call or a token request.</Text>
    <Card><Heading title="Demo setup" detail="Both devices use this build’s Agora test project and need a different test user." />
      <Text style={layout.muted}>The standalone app generates and renews its own tokens. No backend server is needed.</Text></Card>
  </View>;
}
