import { Pressable, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import type { DemoRoute } from '../../navigation/DemoNavigation';
import { demoSession } from '../../sdk/CallingSetup';
import { useDemo } from '../CallingDemoContext';
import { colors, layout } from '../theme/DemoTheme';
import { Avatar } from './Avatar';
import { Badge } from './DemoControls';
import { callText } from '../../presentation/CallPresentation';
import { useCallSeconds } from '../hooks/useCallSeconds';

export function CallingHeader({ route, onBack, compact = false, collapsed = false }:
  { route: DemoRoute; onBack: () => void; compact?: boolean; collapsed?: boolean }) {
  const vm = useDemo();
  const seconds = useCallSeconds(vm.state);
  const top = useSafeAreaInsets().top;
  const name = demoSession.users.nameOf(vm.setup.userId);
  const title = { users: 'Choose your user', credentials: 'Review credentials', connecting: 'Signing in', lobby: name, call: '' }[route];
  const subtitle = { users: 'Connect a different user on each phone.', credentials: `${name} · ${vm.setup.userId}`,
    connecting: `Connecting this device to ${vm.provider.name}…`, lobby: `${vm.setup.userId} · a new room per call`, call: '' }[route];
  return <View><View style={{ backgroundColor: colors.navy, paddingTop: compact ? 12 : top + 8, paddingHorizontal: 20, paddingBottom: collapsed ? 6 : 22, gap: collapsed ? 0 : 14 }}>
    <View style={[layout.row, { minHeight: 44 }]}>{route !== 'users' ? <Pressable accessibilityRole="button" accessibilityLabel="Back" onPress={onBack} style={{ paddingVertical: 12, paddingRight: 6 }}>
      <Text style={{ color: colors.onNavy, fontWeight: '700' }}>‹ Back</Text></Pressable> : null}
      <Text numberOfLines={1} style={{ flex: 1, color: collapsed ? colors.onNavy : colors.onNavyMuted, fontSize: collapsed ? 16 : 13, fontWeight: '600' }}>{collapsed ? title : 'Lokal Calling SDK'}</Text>
      {!collapsed ? <Text style={{ color: colors.onNavy, fontSize: 11, fontWeight: '700', backgroundColor: colors.navyRaised, borderRadius: 99, paddingHorizontal: 10, paddingVertical: 6 }}>RN demo</Text> : null}
    </View>
    {!collapsed ? <><View style={layout.row}>{route === 'lobby' ? <Avatar name={name} size={56} /> : null}<View style={layout.grow}>
      <Text style={{ color: colors.white, fontSize: 28, lineHeight: 34, fontWeight: '800' }}>{title}</Text>
      <Text style={{ color: colors.onNavyMuted, fontSize: 14, lineHeight: 20, marginTop: 4 }}>{subtitle}</Text></View></View>
    <View style={[layout.row, { gap: 28 }]}>{[[String(demoSession.users.list().length), 'users'], [vm.provider.name, 'provider'],
      [String(new Set(vm.entries.filter((entry) => entry.kind === 'event' && entry.callId).map((entry) => entry.callId)).size), 'calls']].map(([value, label]) =>
      <View key={label}><Text style={{ fontSize: 18, fontWeight: '800', color: colors.white }}>{value}</Text><Text style={{ color: colors.onNavyMuted, fontSize: 11, marginTop: 3 }}>{label}</Text></View>)}</View></> : null}
  </View>{route === 'lobby' && !collapsed ? <View style={[layout.wrap, { padding: 14 }]}>
    <Badge label={vm.connection.state.toLowerCase()} tone={vm.connection.state === 'CONNECTED' ? 'good' : 'warn'} />
    <Badge label={callText(vm.state, false, seconds)} tone={vm.state.status.type === 'failed' ? 'bad' : 'neutral'} />
    <Badge label={vm.permission.startOnSpeaker ? 'starts on speaker' : 'starts on earpiece'} />
  </View> : null}</View>;
}
