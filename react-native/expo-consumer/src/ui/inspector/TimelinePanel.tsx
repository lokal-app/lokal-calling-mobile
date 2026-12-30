import { useEffect, useState, useSyncExternalStore } from 'react';
import { FlatList, Text, View } from 'react-native';
import { timeline } from '../../sdk/CallingSetup';
import { isNonFatal, keepsEntry, kindLabel, mergedEntries, rawText, TIMELINE_LIMIT, timelineFilters, VENDOR_LIMIT, timelineText, utcTime, type TimelineEntry, type TimelineFilter } from '../../timeline/DemoTimeline';
import { useDemo } from '../CallingDemoContext';
import { CodeBlock, FilterPill, SectionHeading, TextAction, tones } from '../components/DemoControls';
import { colors, mono } from '../theme/DemoTheme';
import { CopyAction } from './CopyAction';

/** The summary shows this many lines until it is opened. */
const SUMMARY_LINES = 3;
/** A summary this long is surely cut, so it gets "Show more" before it is measured. */
const LONG_SUMMARY = 130;

/** One entry: title and kind, time, summary, and raw data on demand. */
function Entry({ entry, expanded, onToggle }: { entry: TimelineEntry; expanded: boolean; onToggle: () => void }) {
  const raw = entry.data !== undefined;
  // A summary that fills every line may be cut, whatever its length: the screen's width and the text size decide.
  const [filled, setFilled] = useState(false);
  const more = raw || expanded || filled || entry.summary.length > LONG_SUMMARY || entry.summary.includes('\n');
  // A non-fatal is a red card with a filled label, so it can't be read past.
  const nonFatal = isNonFatal(entry);
  return <View style={nonFatal ? { marginTop: 10, paddingTop: 10, paddingHorizontal: 10, borderRadius: 10, borderWidth: 1, borderColor: colors.red, backgroundColor: colors.redSoft } : { paddingTop: 10 }}>
    <View style={{ flexDirection: 'row', alignItems: 'flex-start' }}>
      <Text style={{ flex: 1, color: entry.tone === 'bad' ? colors.red : colors.ink, fontSize: 13, fontWeight: '800' }}>{entry.title}</Text>
      {nonFatal ? <Text style={{ marginLeft: 12, borderRadius: 99, overflow: 'hidden', backgroundColor: colors.red, paddingHorizontal: 8, paddingVertical: 3, color: colors.white, fontSize: 10, fontWeight: '800' }}>NON-FATAL</Text>
        : <Text style={{ marginLeft: 12, color: tones[entry.tone][1], fontSize: 11, fontWeight: '700' }}>{kindLabel(entry.kind)}</Text>}</View>
    <Text style={{ marginTop: 2, color: colors.muted, fontFamily: mono, fontSize: 10 }}>{utcTime(entry.at)}</Text>
    <Text selectable numberOfLines={expanded ? undefined : SUMMARY_LINES} onTextLayout={(event) => { if (event.nativeEvent.lines.length >= SUMMARY_LINES) setFilled(true); }} style={{ marginTop: 4, color: colors.body, fontFamily: mono, fontSize: 11, lineHeight: 16 }}>{entry.summary}</Text>
    {more ? <View style={{ flexDirection: 'row', alignItems: 'center', marginLeft: -8 }}>
      <TextAction label={raw ? expanded ? 'Hide raw' : 'Show raw' : expanded ? 'Show less' : 'Show more'} name={`${expanded ? 'Hide' : 'Show'} raw ${entry.title}`} onPress={onToggle} />
      <CopyAction label={`Copy ${entry.title}`} text={() => entry.kind === 'log' ? timelineText([entry]) : raw ? rawText(entry.data) : entry.summary} /></View> : null}
    {expanded && raw ? <View style={{ marginTop: 6 }}><CodeBlock value={entry.data} /></View> : null}
    <View style={{ marginTop: 10, height: 1, backgroundColor: nonFatal ? 'transparent' : colors.line }} />
  </View>;
}

/** Newest first, grouped by call, with filters, Copy all and Clear. */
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
  const nonFatals = all.filter(isNonFatal).length;
  const entries = all.filter((entry) => keepsEntry(filter, entry, vm.call?.callId)).slice().reverse();
  return <FlatList data={entries} keyExtractor={(entry) => String(entry.id)} renderItem={({ item, index }) => <>
    {/* A header wherever a run of entries for one call starts. */}
    {item.callId && item.callId !== entries[index - 1]?.callId ? <Text selectable style={{ marginTop: 12, borderRadius: 8, overflow: 'hidden', backgroundColor: '#F1F4F9',
      paddingHorizontal: 10, paddingVertical: 6, color: colors.body, fontFamily: mono, fontSize: 11, fontWeight: '700' }}>Call {item.callId}</Text> : null}
    <Entry entry={item} expanded={opened.has(item.id)} onToggle={() => setOpened((current) => {
      const next = new Set(current); if (next.has(item.id)) next.delete(item.id); else next.add(item.id); return next;
    })} /></>}
    contentContainerStyle={{ paddingHorizontal: 16, paddingTop: 12, paddingBottom: 16 }} keyboardShouldPersistTaps="handled"
    ListHeaderComponent={<View>
      <SectionHeading title="Timeline" copy={`Newest first · times in UTC · the last ${TIMELINE_LIMIT} are kept, and Stream's last ${VENDOR_LIMIT}.`}
        trailing={<View style={{ flexDirection: 'row' }}><CopyAction label="Copy all" text={() => timelineText(all)} />
          <TextAction label="Clear" onPress={() => { timeline.clear(); setOpened(new Set()); }} /></View>} />
      <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 6, marginTop: 10, marginBottom: 6 }}>
        {timelineFilters.filter((name) => name !== 'This call' || vm.call !== null).map((name) =>
          // Red, with a count, once there is one.
          <FilterPill key={name} label={name === 'Non-fatals' && nonFatals > 0 ? `${name} · ${nonFatals}` : name} alert={name === 'Non-fatals' && nonFatals > 0}
            selected={filter === name} onPress={() => setFilter(name)} />)}
        <FilterPill label={`Stream's own · ${vendorEntries.length}`} selected={withVendor} onPress={() => setWithVendor((current) => !current)} /></View></View>}
    ListEmptyComponent={<Text style={{ marginTop: 12, color: colors.muted, fontSize: 13 }}>
      {all.length === 0 ? 'Nothing recorded yet. Connect to see the SDK at work.' : 'No entries match this filter.'}</Text>} />;
}
