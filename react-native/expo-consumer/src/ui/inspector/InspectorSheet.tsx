import { useEffect, useMemo, useRef, useState } from 'react';
import { Animated, BackHandler, Keyboard, PanResponder, Pressable, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useDemo } from '../CallingDemoContext';
import { colors, layout } from '../theme/DemoTheme';
import { TimelinePanel } from './TimelinePanel';
import { StatePanel } from './StatePanel';
import { TestDataPanel } from './TestDataPanel';

export const INSPECTOR_PEEK = 74;
type Tab = 'Timeline' | 'State' | 'Test data';

export function InspectorSheet({ availableHeight }: { availableHeight: number }) {
  const vm = useDemo();
  const insets = useSafeAreaInsets();
  const [open, setOpen] = useState(false);
  const [tab, setTab] = useState<Tab>('Timeline');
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
  if (availableHeight === 0 || (!open && vm.keyboardVisible)) return null;
  return <Animated.View style={{ position: 'absolute', bottom: 0, left: 0, right: 0, height: panelHeight, paddingBottom: insets.bottom,
    borderTopLeftRadius: 20, borderTopRightRadius: 20, borderWidth: 1, borderColor: colors.line, backgroundColor: colors.white,
    shadowColor: '#000', shadowOpacity: 0.12, shadowRadius: 12, elevation: 10,
    transform: [{ translateY: progress.interpolate({ inputRange: [0, 1], outputRange: [panelHeight - INSPECTOR_PEEK - insets.bottom, 0] }) }] }}>
    <View {...drag.panHandlers}><Pressable accessibilityRole="button" accessibilityLabel={open ? 'Close Inspector' : 'Open Inspector'} accessibilityState={{ expanded: open }}
      onPress={() => setOpen(!open)} style={{ minHeight: INSPECTOR_PEEK, paddingHorizontal: 18, paddingVertical: 10, gap: 4 }}>
      <View style={{ alignSelf: 'center', height: 3, width: 32, borderRadius: 2, backgroundColor: colors.line }} />
      <View style={layout.row}><Text style={{ color: colors.ink, fontWeight: '700', fontSize: 15 }}>Inspector</Text><Text style={layout.muted}>· {vm.entries.length} entries</Text>
        <Text style={{ marginLeft: 'auto', color: colors.blue }}>{open ? '⌄' : '⌃'}</Text></View>
      <Text numberOfLines={1} style={layout.muted}>{latest ? `${latest.kind} · ${latest.title} · ${latest.summary}` : 'Nothing recorded yet.'}</Text>
    </Pressable></View>
    {open ? <><View style={{ flexDirection: 'row', borderBottomWidth: 1, borderColor: colors.line }}>{(['Timeline', 'State', 'Test data'] as const).map((name) =>
      <Pressable key={name} accessibilityRole="tab" accessibilityState={{ selected: tab === name }} onPress={() => setTab(name)} style={{ flex: 1, padding: 14,
        borderBottomWidth: 2, borderBottomColor: tab === name ? colors.blue : 'transparent' }}>
        <Text style={{ color: tab === name ? colors.blue : colors.muted, textAlign: 'center', fontWeight: tab === name ? '700' : '500' }}>{name}</Text></Pressable>)}</View>
      <View style={{ flex: 1 }}>{tab === 'Timeline' ? <TimelinePanel /> : tab === 'State' ? <StatePanel /> : <TestDataPanel />}</View></> : null}
  </Animated.View>;
}
