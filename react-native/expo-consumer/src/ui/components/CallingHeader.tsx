import { Pressable, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import type { DemoRoute } from '../../navigation/DemoNavigation';
import { headerMetrics, headerText, statusChips } from '../../presentation/HeaderText';
import { demoSession } from '../../sdk/CallingSetup';
import { useDemo } from '../CallingDemoContext';
import { colors } from '../theme/DemoTheme';
import { StatusChip } from './DemoControls';

/**
 * The navy header for `route`: this device's user. The lobby adds its numbers, and the status chips under it. The
 * call screen has none: it draws its own. `collapsed` (the keyboard is up) keeps only the title.
 */
export function CallingHeader({ route, onBack, compact = false, collapsed = false }:
  { route: DemoRoute; onBack: () => void; compact?: boolean; collapsed?: boolean }) {
  const vm = useDemo();
  const top = useSafeAreaInsets().top;
  const names = vm.providers.map((row) => row.name);
  const text = headerText(route, { id: vm.setup.userId, name: demoSession.users.nameOf(vm.setup.userId) },
    names.length > 0 ? names : [vm.provider.name], vm.provider.summary(vm.setup));
  const lobby = route === 'lobby';
  return <View><View style={{ backgroundColor: colors.navy, paddingTop: compact ? 8 : top + 8, paddingHorizontal: 20, paddingBottom: collapsed ? 6 : 20 }}>
    <View style={{ flexDirection: 'row', alignItems: 'center', minHeight: 48 }}>
      {route !== 'users' ? <Pressable accessibilityRole="button" accessibilityLabel={text.back} onPress={onBack} style={{ paddingVertical: 12, paddingRight: 12 }}>
        <Text style={{ color: colors.onNavy, fontSize: 14, fontWeight: '700' }}>‹ {text.back}</Text></Pressable> : null}
      <Text numberOfLines={1} style={{ flex: 1, color: collapsed ? colors.onNavy : colors.onNavyMuted, fontSize: collapsed ? 16 : 14, fontWeight: '600' }}>{collapsed ? text.title : 'Lokal Calling SDK'}</Text>
      {!collapsed ? <Text style={{ color: colors.onNavy, fontSize: 12, fontWeight: '700', backgroundColor: colors.navyRaised, borderRadius: 99, overflow: 'hidden', paddingHorizontal: 10, paddingVertical: 5 }}>RN demo</Text> : null}
    </View>
    {!collapsed ? <View style={{ marginTop: 12 }}>
      <Text accessibilityRole="header" style={{ color: colors.white, fontSize: 28, lineHeight: 32, fontWeight: '800' }}>{text.title}</Text>
      <Text style={{ color: colors.onNavyMuted, fontSize: 14, lineHeight: 20, marginTop: 4 }}>{text.subtitle}</Text></View> : null}
    {lobby && !collapsed ? <View style={{ flexDirection: 'row', alignItems: 'center', marginTop: 18 }}>
      {headerMetrics(vm.connection, vm.entries).map((metric, index) => <View key={metric.label} style={{ flexDirection: 'row', alignItems: 'center' }}>
        {index > 0 ? <View style={{ marginHorizontal: 18, width: 1, height: 30, backgroundColor: colors.navyLine }} /> : null}
        <View><Text style={{ color: colors.white, fontSize: 18, fontWeight: '800' }}>{metric.value}</Text>
          <Text style={{ color: colors.onNavyMuted, fontSize: 12, marginTop: 2 }}>{metric.label}</Text></View></View>)}</View> : null}
  </View>{lobby && !collapsed ? <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 6, paddingHorizontal: 16, paddingVertical: 12 }}>
    {statusChips(vm.connection, vm.state, vm.permission.startOnSpeaker).map((chip) => <StatusChip key={chip.label} label={chip.label} tone={chip.tone} />)}
  </View> : null}</View>;
}
