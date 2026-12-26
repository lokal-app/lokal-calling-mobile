import { useState } from 'react';
import { ScrollView, Switch, Text, View } from 'react-native';
import type { ProviderConnection } from '@lokal-dev/react-native-calling';
import { SPLIT_PERCENTS } from '../../data/DemoSettings';
import { callController, demoSession, timeline } from '../../sdk/CallingSetup';
import { useDemo } from '../CallingDemoContext';
import { Choice, DemoButton, SectionHeading } from '../components/DemoControls';
import { Avatar } from '../components/Avatar';
import { AddUserCard } from '../components/AddUserCard';
import { colors } from '../theme/DemoTheme';

const ready = (connection: ProviderConnection) => connection.state === 'CONNECTED';
const waiting = (connection: ProviderConnection) => connection.state === 'CONNECTING' || connection.state === 'RECONNECTING';

/** A provider's login in a few words, with why it's down if it failed. */
export function providerStatusText(connection: ProviderConnection): string {
  if (ready(connection)) return 'connected';
  if (waiting(connection)) return connection.state.toLowerCase();
  return connection.error ? `offline · ${connection.error.code}` : 'offline';
}

function Divider({ top }: { top: number }) { return <View style={{ marginTop: top, height: 1, backgroundColor: colors.line }} />; }

/**
 * The lobby: who this phone calls, and a call button for each provider it signed in to. With two providers, also the
 * backend's backup call and its own pick. A call itself shows on the call screen.
 */
export function LobbyScreen() {
  const vm = useDemo();
  const [adding, setAdding] = useState(false);
  const name = demoSession.users.nameOf(vm.setup.partnerId);
  const rows = vm.providers;
  // One call at a time, whatever its provider.
  const free = !vm.ongoing;
  const record = (title: string, summary: string) => timeline.record('backend', title, summary, undefined, { summary, tone: 'good' });
  return <View style={{ padding: 16, gap: 12 }}>
    <View style={{ backgroundColor: colors.white, borderWidth: 1, borderColor: colors.line, borderRadius: 18, padding: 16 }}>
      <SectionHeading title="Your test partner" copy="Call them from here. The other phone connects as this user." />
      <View style={{ flexDirection: 'row', alignItems: 'center', marginTop: 14 }}><Avatar name={name} size={44} />
        <View style={{ marginLeft: 12, flex: 1 }}><Text style={{ color: colors.ink, fontSize: 15, fontWeight: '700' }}>{name} · {vm.setup.partnerId}</Text>
          <Text style={{ color: colors.muted, fontSize: 12 }}>{rows.some((row) => ready(row.connection)) ? 'Ready to call'
            : rows.some((row) => waiting(row.connection)) ? 'Reconnecting: a call waits for it' : 'Waiting for the connection'}</Text></View></View>
      <ScrollView horizontal showsHorizontalScrollIndicator={false} style={{ marginTop: 12 }} contentContainerStyle={{ gap: 8 }} keyboardShouldPersistTaps="handled">
        {demoSession.users.list().filter((user) => user.id !== vm.setup.userId).map((user) =>
          <Choice key={user.id} label={`${user.name} · ${user.id}`} selected={user.id === vm.setup.partnerId} onPress={() => demoSession.choosePartner(user.id)} />)}
        <Choice label="+ New user" selected={adding} onPress={() => setAdding(!adding)} /></ScrollView>
      {adding ? <View style={{ marginTop: 12 }}><AddUserCard onAdded={(id) => { demoSession.choosePartner(id); setAdding(false); }} /></View> : null}
      {/* A button stays on while its provider is offline: that call is how a failure, and its backup, is tested. */}
      <View style={{ flexDirection: 'row', gap: 8, marginTop: 16 }}>{rows.map((row) => <View key={row.mode} style={{ flex: 1 }}>
        <DemoButton wide label={rows.length > 1 ? `Call on ${row.name}` : 'Start audio call'} disabled={!free}
          onPress={() => { void vm.run('call()', () => callController.call(row.mode)); }} />
        <Text style={{ marginTop: 6, marginLeft: 2, fontSize: 12, fontWeight: '600',
          color: ready(row.connection) ? colors.green : waiting(row.connection) ? colors.muted : colors.red }}>{providerStatusText(row.connection)}</Text></View>)}</View>
      {rows.length > 1 ? <>
        <Divider top={16} />
        <View style={{ flexDirection: 'row', alignItems: 'center', marginTop: 12 }}>
          <View style={{ flex: 1 }}><Text style={{ color: colors.ink, fontSize: 14, fontWeight: '700' }}>Backup call</Text>
            <Text style={{ color: colors.muted, fontSize: 12, lineHeight: 17 }}>If a call fails on its provider, the backend calls again on the other.</Text></View>
          <Switch accessibilityLabel="Backup call" value={vm.setup.backup} trackColor={{ true: colors.blue, false: colors.line }}
            onValueChange={(backup) => { demoSession.update({ backup }); record('backup call', backup ? 'on' : 'off'); }} /></View>
        <Divider top={12} />
        <Text style={{ marginTop: 12, color: colors.muted, fontSize: 12, lineHeight: 17 }}>Or let the backend pick the provider, as in an A/B test. The SDK never picks.</Text>
        <ScrollView horizontal showsHorizontalScrollIndicator={false} style={{ marginTop: 8 }} contentContainerStyle={{ gap: 8 }}>
          {SPLIT_PERCENTS.map((percent) => <Choice key={percent} label={`${percent}% Agora`} selected={percent === vm.setup.splitPercent}
            onPress={() => { demoSession.update({ splitPercent: percent }); record("backend's split", `split: ${percent}% agora, ${100 - percent}% stream`); }} />)}</ScrollView>
        <View style={{ marginTop: 8 }}><DemoButton wide secondary label="Let the backend pick" disabled={!free}
          onPress={() => { void vm.run('call()', () => callController.call('split')); }} /></View>
      </> : null}
    </View>
  </View>;
}
