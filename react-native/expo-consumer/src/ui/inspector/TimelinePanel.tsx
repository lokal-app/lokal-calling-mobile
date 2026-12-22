import { useEffect, useState, useSyncExternalStore } from 'react';
import { FlatList, Pressable, Text, View } from 'react-native';
import { timeline } from '../../sdk/CallingSetup';
import { keepsEntry, mergedEntries, rawText, TIMELINE_LIMIT, timelineFilters, VENDOR_LIMIT, timelineText, utcTime, type TimelineEntry, type TimelineFilter } from '../../timeline/DemoTimeline';
import { useDemo } from '../CallingDemoContext';
import { ActionButton, Badge, Choice, CodeBlock } from '../components/DemoControls';
import { colors, layout, mono } from '../theme/DemoTheme';
import { CopyAction } from './CopyAction';

function Entry({ entry, expanded, onToggle }: { entry: TimelineEntry; expanded: boolean; onToggle: () => void }) {
  return <View style={{ borderBottomWidth: 1, borderBottomColor: colors.line, paddingVertical: 12, gap: 6 }}>
    <View style={[layout.row, { alignItems: 'flex-start' }]}><Text style={[layout.grow, { color: entry.tone === 'bad' ? colors.red : colors.ink, fontSize: 13, fontWeight: '800' }]}>{entry.title}</Text>
      <Badge label={entry.kind} tone={entry.tone} /></View>
    <Text style={[layout.muted, { fontFamily: mono, fontSize: 10 }]}>{utcTime(entry.at)} UTC</Text>
    <Text selectable numberOfLines={expanded ? undefined : 3} style={{ color: colors.body, fontFamily: mono, fontSize: 11, lineHeight: 17 }}>{entry.summary}</Text>
    <View style={layout.wrap}><Pressable accessibilityRole="button" accessibilityLabel={`${expanded ? 'Hide' : 'Show'} raw ${entry.title}`}
      accessibilityState={{ expanded }} onPress={onToggle} style={{ minHeight: 40, paddingVertical: 10, justifyContent: 'center' }}>
      <Text style={{ color: colors.blue, fontSize: 12, fontWeight: '700' }}>{entry.data !== undefined ? expanded ? 'Hide raw' : 'Show raw' : expanded ? 'Show less' : 'Show more'}</Text>
    </Pressable><CopyAction label={`Copy ${entry.title}`} text={() => entry.kind === 'log' ? timelineText([entry]) : entry.data === undefined ? entry.summary : rawText(entry.data)} /></View>
    {expanded && entry.data !== undefined ? <CodeBlock value={entry.data} /> : null}
  </View>;
}

export function TimelinePanel() {
  const vm = useDemo();
  const [filter, setFilter] = useState<TimelineFilter>('All');
  const [opened, setOpened] = useState<Set<number>>(() => new Set());
  // "This call" goes away with the call. Left selected, it would hide every entry with no choice shown as picked.
  const hasCall = vm.call !== null;
  useEffect(() => { if (!hasCall) setFilter((current) => current === 'This call' ? 'All' : current); }, [hasCall]);
  // The provider's own lines, such as Stream's: about a thousand a call, so hidden until asked for.
  const [withVendor, setWithVendor] = useState(false);
  const vendorEntries = useSyncExternalStore(timeline.subscribe, timeline.getVendorSnapshot);
  const all = withVendor ? mergedEntries(vm.entries, vendorEntries) : vm.entries;
  const entries = all.filter((entry) => keepsEntry(filter, entry, vm.call?.callId)).slice().reverse();
  return <FlatList data={entries} keyExtractor={(entry) => String(entry.id)} renderItem={({ item, index }) => <>
    {item.callId && item.callId !== entries[index - 1]?.callId ? <Text selectable style={{ color: colors.body, fontFamily: mono, fontSize: 11,
      backgroundColor: '#F1F4F9', borderRadius: 8, padding: 10, marginTop: 12 }}>Call {item.callId}</Text> : null}
    <Entry entry={item} expanded={opened.has(item.id)} onToggle={() => setOpened((current) => {
      const next = new Set(current); if (next.has(item.id)) next.delete(item.id); else next.add(item.id); return next;
    })} /></>}
    contentContainerStyle={{ paddingHorizontal: 16, paddingBottom: 28 }} keyboardShouldPersistTaps="handled"
    ListHeaderComponent={<View style={{ paddingVertical: 14, gap: 10 }}><View style={layout.row}><Text style={[layout.title, layout.grow]}>Timeline</Text>
      <CopyAction label="Copy all" text={() => timelineText(all)} /><ActionButton label="Clear" secondary compact onPress={() => { timeline.clear(); setOpened(new Set()); }} /></View>
      <Text style={layout.muted}>Newest first · times in UTC · the last {TIMELINE_LIMIT} are kept, and Stream's last {VENDOR_LIMIT}.</Text>
      <View style={layout.wrap}>{timelineFilters.filter((name) => name !== 'This call' || vm.call !== null).map((name) =>
        <Choice key={name} label={name} selected={filter === name} onPress={() => setFilter(name)} />)}
        <Choice label={`Stream's own · ${vendorEntries.length}`} selected={withVendor} onPress={() => setWithVendor((current) => !current)} /></View></View>}
    ListEmptyComponent={<Text style={[layout.muted, { paddingVertical: 20 }]}>{all.length === 0 ? 'Nothing recorded yet. Connect to see the SDK at work.' : 'No entries match this filter.'}</Text>} />;
}
