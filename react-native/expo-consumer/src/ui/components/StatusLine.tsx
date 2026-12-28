import { useEffect, useRef, useState } from 'react';
import { Modal, Pressable, ScrollView, StatusBar, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { inspector } from '../../sdk/CallingSetup';
import { displayStatus } from '../../presentation/DemoStatus';
import { useDemo } from '../CallingDemoContext';
import { CopyAction } from '../inspector/CopyAction';
import { colors, mono } from '../theme/DemoTheme';

/** The whole of an error, on a page of its own: it scrolls, and its text can be selected or copied. */
function ErrorPage({ text, onClose }: { text: string; onClose: () => void }) {
  const insets = useSafeAreaInsets();
  return <Modal visible animationType="slide" onRequestClose={onClose}>
    <StatusBar barStyle="dark-content" />
    <View style={{ flex: 1, backgroundColor: colors.paper, paddingTop: insets.top, paddingLeft: insets.left, paddingRight: insets.right }}>
      <View style={{ flexDirection: 'row', alignItems: 'center', paddingLeft: 20, paddingRight: 8, paddingTop: 8 }}>
        <Text accessibilityRole="header" style={{ flex: 1, color: colors.red, fontSize: 20, fontWeight: '700' }}>Error</Text>
        <CopyAction text={() => text} />
        <Pressable accessibilityRole="button" accessibilityLabel="Close" onPress={onClose} style={{ minHeight: 40, paddingHorizontal: 12, justifyContent: 'center' }}>
          <Text style={{ color: colors.blue, fontSize: 12, fontWeight: '700' }}>Close</Text></Pressable>
      </View>
      <ScrollView contentContainerStyle={{ paddingHorizontal: 20, paddingTop: 12, paddingBottom: 12 + insets.bottom }}>
        <Text selectable style={{ color: colors.ink, fontSize: 13, lineHeight: 20, fontFamily: mono }}>{text}</Text></ScrollView>
    </View>
  </Modal>;
}

/**
 * The line above the Inspector: the call's or the connection's status, or what a command was refused for. An error
 * is one red line, and a tap opens the whole of it. [errorsOnly] is the call screen, which shows its own status: only
 * an error has a line there.
 */
export function StatusLine({ errorsOnly, focused }: { errorsOnly: boolean; focused: boolean }) {
  const vm = useDemo();
  // The error being read in full. It keeps its text while open, though the line may have moved on.
  const [opened, setOpened] = useState<string | null>(null);
  const shown = displayStatus(vm.state, vm.connection, vm.provider.name);
  // A command's own message stays until the call or the connection has something new to say.
  const key = `${JSON.stringify(vm.state.status)}|${vm.connection.state}|${vm.connection.error?.message ?? ''}`;
  const first = useRef(true);
  // Only a message that was already on the line is cleared: one set along with the change is new, and stays.
  const seen = useRef('');
  useEffect(() => {
    const message = inspector.getSnapshot().message;
    if (first.current) first.current = false; else if (message && message === seen.current) inspector.update({ message: '', messageIsError: false });
  }, [key]);
  useEffect(() => { seen.current = vm.inspection.message; });
  // The page closes when its screen is left, so it never covers a call that just came in.
  useEffect(() => { if (!focused) setOpened(null); }, [focused]);
  const status = vm.inspection.message ? { text: vm.inspection.message, isError: vm.inspection.messageIsError } : shown;
  return <>
    {status.isError ? <Pressable accessibilityRole="button" accessibilityLabel="Show the whole error" onPress={() => setOpened(status.text)}
      style={{ marginHorizontal: 12, marginVertical: 6, borderRadius: 10, backgroundColor: colors.redSoft, paddingHorizontal: 12, paddingVertical: 10, flexDirection: 'row', alignItems: 'center' }}>
      <Text numberOfLines={1} style={{ flex: 1, color: colors.red, fontSize: 13, fontWeight: '600' }}>{status.text.split('\n')[0]}</Text>
      <Text style={{ marginLeft: 10, color: colors.red, fontSize: 12, fontWeight: '700' }}>Details ›</Text></Pressable>
      : errorsOnly ? null : <Text style={{ paddingHorizontal: 20, paddingVertical: 10, color: colors.muted, fontSize: 13 }}>{status.text}</Text>}
    {opened !== null && focused ? <ErrorPage text={opened} onClose={() => setOpened(null)} /> : null}
  </>;
}
