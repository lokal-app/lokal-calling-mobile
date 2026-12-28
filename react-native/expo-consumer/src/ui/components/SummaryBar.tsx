import { useState, useSyncExternalStore } from 'react';
import { Pressable, Text, View } from 'react-native';
import { summaries } from '../../sdk/CallingSetup';
import { summaryHead, type SummaryOutcome } from '../../presentation/SummaryGuide';
import { providerOfCode } from '../../providers/DemoProvider';
import { CallSummaryScreen } from '../screens/CallSummaryScreen';
import { colors } from '../theme/DemoTheme';

const onDark: Record<SummaryOutcome, string> = { ENDED: colors.greenSoft, NOT_CONNECTED: colors.amberSoft, FAILED: colors.redSoft };

/**
 * The last finished call in a dark bar, like a snackbar: a dot in the outcome's colour, what happened, and the
 * provider, direction and reason under it. It stays until the tester closes it or the next call ends. A tap on it,
 * or on "Details", opens the whole summary.
 */
export function SummaryBar() {
  const summary = useSyncExternalStore(summaries.subscribe, summaries.getSnapshot);
  const [open, setOpen] = useState(false);
  if (!summary) return null;
  const head = summaryHead(summary, providerOfCode(summary.provider)?.name ?? summary.provider);
  // Three controls side by side, none inside another: a screen reader can't reach a button inside a button.
  return <View style={{ marginHorizontal: 12, marginVertical: 6, borderRadius: 14, backgroundColor: colors.navy, paddingRight: 4, flexDirection: 'row', alignItems: 'center' }}>
    <Pressable accessibilityRole="button" accessibilityLabel={`Show the call summary. ${head.title}. ${head.subtitle}`} onPress={() => setOpen(true)}
      style={{ flex: 1, minHeight: 48, paddingLeft: 16, flexDirection: 'row', alignItems: 'center' }}>
      <View style={{ width: 10, height: 10, borderRadius: 5, backgroundColor: onDark[head.outcome] }} />
      <View style={{ flex: 1, paddingLeft: 12, paddingVertical: 10 }}>
        <Text numberOfLines={1} style={{ color: colors.white, fontSize: 14, fontWeight: '700' }}>{head.title}</Text>
        <Text numberOfLines={1} style={{ color: colors.onNavyMuted, fontSize: 12 }}>{head.subtitle}</Text></View></Pressable>
    <Pressable accessibilityRole="button" accessibilityLabel="Details" onPress={() => setOpen(true)} style={{ minHeight: 48, paddingHorizontal: 12, justifyContent: 'center' }}>
      <Text style={{ color: colors.code, fontWeight: '700', fontSize: 13 }}>Details</Text></Pressable>
    <Pressable accessibilityRole="button" accessibilityLabel="Close the call summary" onPress={summaries.close} style={{ minHeight: 48, paddingHorizontal: 12, justifyContent: 'center' }}>
      <Text style={{ color: colors.onNavyMuted, fontSize: 15, fontWeight: '700' }}>✕</Text></Pressable>
    <CallSummaryScreen summary={open ? summary : null} onClose={() => setOpen(false)} />
  </View>;
}
