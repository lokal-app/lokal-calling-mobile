import { Text, View } from 'react-native';
import { alsoConnectsNote } from '../../presentation/HeaderText';
import { callController, permissions, setupController } from '../../sdk/CallingSetup';
import { useDemo } from '../CallingDemoContext';
import { ActionButton, StatusChip, TextAction, ToggleRow } from '../components/DemoControls';
import { LifetimeChips } from '../components/LifetimeChips';
import { OutlinedField } from '../components/OutlinedField';
import { colors } from '../theme/DemoTheme';

const note = { color: colors.muted, fontSize: 12, lineHeight: 17 } as const;

/**
 * The setup for the next connection, drawn from the provider's fields: its settings, then its credentials, made here
 * or typed by hand for a manual test.
 */
export function CredentialsScreen() {
  const vm = useDemo();
  const problem = setupController.problem();
  const manual = vm.setup.manualCredentials;
  const fields = vm.provider.fields(vm.setup);
  const also = alsoConnectsNote(vm.providers.slice(1).map((row) => row.name));
  const input = (field: typeof fields[number], label: string, editable: boolean) => <OutlinedField key={field.key} label={label} value={vm.setup[field.key]}
    multiline={field.multiline} editable={editable} onChangeText={(value) => setupController.edit(field.key, value.trim())} />;
  return <View style={{ padding: 16, gap: 12 }}>
    <Text style={{ color: colors.muted, fontSize: 13 }}>{vm.provider.setupNote}</Text>
    {also ? <Text style={{ borderRadius: 12, overflow: 'hidden', backgroundColor: colors.blueSoft, padding: 12, color: colors.ink, fontSize: 13, lineHeight: 19 }}>{also}</Text> : null}
    {/* What the provider's backend did for this user, step by step. A failed step offers Retry. */}
    <View style={{ backgroundColor: colors.white, borderWidth: 1, borderColor: colors.line, borderRadius: 18, padding: 16 }}>
      <Text accessibilityRole="header" style={{ color: colors.ink, fontSize: 15, fontWeight: '700' }}>Backend steps</Text>
      <Text style={{ marginTop: 2, marginBottom: 6, color: colors.muted, fontSize: 12 }}>What the host's backend does for this user. The demo plays it.</Text>
      {vm.preparation.steps.map((step) => <View key={step.kind} style={{ flexDirection: 'row', alignItems: 'center', gap: 10, paddingVertical: 4 }}>
        <View style={{ flex: 1 }}><Text style={{ color: colors.ink, fontSize: 14, fontWeight: '600' }}>{step.title}</Text>
          {step.detail ? <Text style={{ color: step.state === 'failed' ? colors.red : colors.muted, fontSize: 12 }}>{step.detail}</Text> : null}</View>
        {step.state === 'failed' ? <TextAction label="Retry" onPress={() => { void setupController.retry(); }} />
          : <StatusChip label={step.state} tone={step.state === 'done' ? 'good' : step.state === 'working' ? 'info' : 'neutral'} />}</View>)}
      {vm.preparation.steps.length === 0 ? <ActionButton label="Get credentials" secondary onPress={() => { void setupController.prepare(); }} /> : null}
    </View>
    {fields.filter((field) => field.setting).map((field) => input(field, field.label, true))}
    <ToggleRow large label="Enter tokens manually" value={manual} onChange={setupController.setManual} />
    {manual ? <>
      {fields.filter((field) => !field.setting).map((field) => input(field, field.label, true))}
      <Text style={note}>{vm.provider.manualNote(vm.setup.userId)}</Text>
    </> : <>
      {fields.filter((field) => !field.setting && field.generatedLabel).map((field) => input(field, field.generatedLabel ?? field.label, false))}
      <View><Text style={{ marginTop: 8, color: colors.ink, fontSize: 13 }}>Token lasts</Text>
        <LifetimeChips value={vm.setup.lifetime} onChange={(value) => { if (value !== null) setupController.setLifetime(value); }} />
        <Text style={note}>Renewed automatically when the SDK asks for it. Short lifetimes test renewal and expiry.</Text></View>
    </>}
    <View><ActionButton label="Refresh token" secondary onPress={() => { void setupController.refresh(); }} />
      {manual ? <Text style={[note, { marginTop: 4 }]}>Refresh token switches back to automatic generation.</Text> : null}</View>
    <View><ToggleRow large label="Start calls on the speaker" value={vm.permission.startOnSpeaker} onChange={permissions.setSpeaker} />
      <ToggleRow large label="Ring with a test sound" value={vm.permission.ringtone !== null} onChange={permissions.setTestRingtone} />
      <Text style={note}>Off: the phone's ringtone. On: the notification sound on Android, the app's test_ring.caf on iPhone.</Text>
      <ToggleRow large label="Ring while app is open" value={vm.permission.foregroundRingingEnabled} onChange={permissions.setForegroundRinging} />
      <ToggleRow large label="Hang up when the app is closed" value={vm.permission.endCallWhenAppClosed} onChange={permissions.setEndCallWhenAppClosed} />
      <ToggleRow large label="Hang up in the call notification" value={vm.permission.showHangUpInNotification} onChange={permissions.setHangUpInNotification} />
      <Text style={note}>These five are the SDK's app-wide options. They apply from the next call.</Text></View>
    <View style={{ marginTop: 12, gap: 8 }}>
      {problem ? <Text style={{ color: colors.muted, fontSize: 13 }}>{problem}</Text> : null}
      <ActionButton label="Connect device" disabled={problem !== null || vm.inspection.connecting}
        onPress={() => { void vm.run('connect()', callController.connect); }} />
      <Text style={[note, { marginTop: 4 }]}>To change the exact JSON sent for a test (options, metadata, token answers), open the Inspector's Test data tab. An edited token answer overrides automatic generation until reset.</Text></View>
  </View>;
}
