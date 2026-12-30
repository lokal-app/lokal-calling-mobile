import { useEffect, useMemo, useRef, useState } from 'react';
import { Animated, BackHandler, Keyboard, PanResponder, Pressable, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { isNonFatal, kindLabel, nonFatalsLabel } from '../../timeline/DemoTimeline';
import { useDemo } from '../CallingDemoContext';
import { tones } from '../components/DemoControls';
import { colors, mono } from '../theme/DemoTheme';
import { TimelinePanel } from './TimelinePanel';
import { StatePanel } from './StatePanel';
import { TestDataPanel } from './TestDataPanel';

/** How much of the closed sheet shows above the system's navigation bar. */
export const INSPECTOR_PEEK = 84;
type Tab = 'Timeline' | 'State' | 'Test data';

/**
 * The developer's view of everything the demo saw. Closed, it peeks the newest entry under the screen; open, it
 * shows the whole timeline. The call controls above it keep working either way.
 */
export function InspectorSheet({ availableHeight }: { availableHeight: number }) {
  const vm = useDemo();
  const insets = useSafeAreaInsets();
  const [open, setOpen] = useState(false);
  const [tab, setTab] = useState<Tab>('Timeline');
  // At most 90% of the screen, so the header (who, and the call timer) stays in view above it.
  const panelHeight = Math.max(0, Math.min(availableHeight - insets.top - 12, availableHeight * 0.9));
  const progress = useRef(new Animated.Value(0)).current;
  useEffect(() => { Animated.timing(progress, { toValue: open ? 1 : 0, duration: 240, useNativeDriver: true }).start(); }, [open, progress]);
  useEffect(() => {
    if (!open) { Keyboard.dismiss(); return; }
    const listener = BackHandler.addEventListener('hardwareBackPress', () => { setOpen(false); return true; });
    return () => listener.remove();
  }, [open]);
  const drag = useMemo(() => PanResponder.create({ onMoveShouldSetPanResponder: (_, gesture) => Math.abs(gesture.dy) > 10 && Math.abs(gesture.dy) > Math.abs(gesture.dx),
    onPanResponderRelease: (_, gesture) => { if (gesture.dy < -20) setOpen(true); else if (gesture.dy > 20) setOpen(false); } }), []);
  const latest = vm.entries[vm.entries.length - 1];
  // Shown on the closed sheet too, so a non-fatal isn't missed.
  const nonFatals = vm.entries.filter(isNonFatal).length;
  if (availableHeight === 0 || (!open && vm.keyboardVisible)) return null;
  return <Animated.View style={{ position: 'absolute', bottom: 0, left: 0, right: 0, height: panelHeight, paddingBottom: insets.bottom,
    borderTopLeftRadius: 18, borderTopRightRadius: 18, backgroundColor: colors.white, shadowColor: '#000', shadowOpacity: 0.12, shadowRadius: 12, elevation: 8,
    transform: [{ translateY: progress.interpolate({ inputRange: [0, 1], outputRange: [panelHeight - INSPECTOR_PEEK - insets.bottom, 0] }) }] }}>
    <View {...drag.panHandlers}>
      <View style={{ alignSelf: 'center', marginTop: 8, marginBottom: 2, height: 4, width: 36, borderRadius: 2, backgroundColor: colors.line }} />
      {/* One line: how many entries there are, and the newest. Tapping it opens or closes the sheet. */}
      <Pressable accessibilityRole="button" accessibilityLabel={open ? 'Close Inspector' : 'Open Inspector'} accessibilityState={{ expanded: open }}
        onPress={() => setOpen(!open)} style={{ flexDirection: 'row', alignItems: 'center', paddingHorizontal: 16, paddingVertical: 10 }}>
        <View style={{ flex: 1 }}>
          <View style={{ flexDirection: 'row', alignItems: 'flex-end' }}><Text style={{ color: colors.ink, fontSize: 15, fontWeight: '700' }}>Inspector</Text>
            <Text style={{ color: colors.muted, fontSize: 12 }}> · {vm.entries.length} entries</Text>
            {nonFatals > 0 ? <Text style={{ color: colors.red, fontSize: 12, fontWeight: '700' }}> · {nonFatalsLabel(nonFatals)}</Text> : null}</View>
          {latest ? <View style={{ flexDirection: 'row', alignItems: 'center', marginTop: 3 }}>
            <Text style={{ color: tones[latest.tone][1], fontSize: 11, fontWeight: '700' }}>{kindLabel(latest.kind)}</Text>
            <Text numberOfLines={1} style={{ flex: 1, marginLeft: 6, color: colors.body, fontFamily: mono, fontSize: 11 }}>{latest.title} · {latest.summary}</Text></View>
            : <Text style={{ marginTop: 3, color: colors.muted, fontSize: 12 }}>Nothing recorded yet.</Text>}
        </View>
        <Text style={{ marginLeft: 12, color: colors.blue, fontSize: 13, fontWeight: '700' }}>{open ? 'Close' : 'Open'}</Text>
      </Pressable></View>
    {/* Text tabs with a blue underline under the chosen one, over a thin line. They fade in as the sheet opens, so none shows under the closed sheet. */}
    <Animated.View pointerEvents={open ? 'auto' : 'none'} style={{ flexDirection: 'row', gap: 20, paddingHorizontal: 16, borderBottomWidth: 1, borderBottomColor: colors.line, opacity: progress }}>
      {(['Timeline', 'State', 'Test data'] as const).map((name) => <Pressable key={name} accessibilityRole="tab" accessibilityState={{ selected: tab === name }}
        onPress={() => setTab(name)} style={{ paddingTop: 10, alignItems: 'stretch' }}>
        <Text style={{ color: tab === name ? colors.blue : colors.muted, fontSize: 14, fontWeight: tab === name ? '700' : '500' }}>{name}</Text>
        <View style={{ marginTop: 8, height: 2, backgroundColor: tab === name ? colors.blue : 'transparent' }} /></Pressable>)}</Animated.View>
    {open ? <View style={{ flex: 1 }}>{tab === 'Timeline' ? <TimelinePanel /> : tab === 'State' ? <StatePanel /> : <TestDataPanel />}</View> : null}
  </Animated.View>;
}
