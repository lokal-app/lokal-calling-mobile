import { useState } from 'react';
import { Modal, Pressable, ScrollView, StatusBar, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import type { CallSummaryJson } from '@lokal-dev/react-native-calling';
import { providerKeys, sections, shortNumbers, summaryHead, timelineSteps, type StepKind, type SummaryOutcome, type SummaryRow, type SummarySection,
  type TimelineStep, type ValueTone } from '../../presentation/SummaryGuide';
import { openAtFirst, summaryLines } from '../../presentation/SummaryTree';
import { providerOfCode } from '../../providers/DemoProvider';
import { CopyAction } from '../inspector/CopyAction';
import { colors, mono } from '../theme/DemoTheme';

const toneColors: Record<ValueTone, string> = { PLAIN: colors.ink, GOOD: colors.green, FAIR: colors.amber, BAD: colors.red };
const lossColors: Record<ValueTone, string> = { PLAIN: 'transparent', GOOD: colors.greenSoft, FAIR: colors.amber, BAD: colors.red };
/** The colour that stands for how a call went: strong for text, soft behind it. */
export const outcomeColors: Record<SummaryOutcome, { strong: string; soft: string }> = {
  ENDED: { strong: colors.green, soft: colors.greenSoft }, NOT_CONNECTED: { strong: colors.amber, soft: colors.amberSoft }, FAILED: { strong: colors.red, soft: colors.redSoft } };
function kindColor(kind: StepKind | null, plain: string): string { return kind === 'GOOD' ? colors.green : kind === 'CARE' ? colors.amber : kind === 'BAD' ? colors.red : plain; }

/** A small text button, as the page's Show, Hide and Close. */
function TextAction({ label, onPress }: { label: string; onPress: () => void }) {
  return <Pressable accessibilityRole="button" accessibilityLabel={label} onPress={onPress} hitSlop={8} style={{ padding: 4 }}>
    <Text style={{ color: colors.blue, fontSize: 12, fontWeight: '700' }}>{label}</Text></Pressable>;
}

/** A white card with a [title], and an [action] on its right when given. */
function SummaryCard({ title, action, onAction, children }: { title: string; action?: string; onAction?: () => void; children: React.ReactNode }) {
  return <View style={{ borderRadius: 14, backgroundColor: colors.white, paddingHorizontal: 16, paddingVertical: 12 }}>
    <View style={{ flexDirection: 'row', alignItems: 'center', marginBottom: 4 }}>
      <Text accessibilityRole="header" style={{ flex: 1, color: colors.ink, fontSize: 15, fontWeight: '700' }}>{title}</Text>
      {action && onAction ? <TextAction label={action} onPress={onAction} /> : null}</View>
    {children}</View>;
}

/** One group of the summary. A tap on a row explains it. A tag says when a value is a guess or wasn't measured. */
function SectionCard({ section, onExplain }: { section: SummarySection; onExplain: (row: SummaryRow) => void }) {
  return <SummaryCard title={section.title}>{section.rows.map((row) => <Pressable key={row.label} accessibilityRole="button" accessibilityLabel={`Explain ${row.label}`}
    onPress={() => onExplain(row)} style={{ flexDirection: 'row', alignItems: 'center', paddingVertical: 7 }}>
    <View style={{ flex: 0.46, alignItems: 'flex-start' }}><Text style={{ color: colors.body, fontSize: 14 }}>{row.label}</Text>
      {row.trust === 'ESTIMATE' ? <Text style={{ marginTop: 2, borderRadius: 50, overflow: 'hidden', backgroundColor: colors.amberSoft, paddingHorizontal: 7, paddingVertical: 1,
        color: colors.amber, fontSize: 10, fontWeight: '700' }}>{row.caution}</Text> : null}</View>
    <Text style={{ flex: 0.54, color: row.trust === 'NOT_MEASURED' ? colors.muted : toneColors[row.tone], fontSize: 14, fontWeight: row.trust === 'NOT_MEASURED' ? '400' : '700' }}>{row.value}</Text>
    <Text style={{ marginLeft: 6, color: colors.muted, fontSize: 13 }}>ⓘ</Text>
  </Pressable>)}</SummaryCard>;
}

/** A piece of the timeline's line: thin and grey, or thick in a stretch's colour. */
function RailPiece({ stretch, hidden, grow = false }: { stretch: StepKind | null; hidden: boolean; grow?: boolean }) {
  return <View style={[{ width: stretch === null ? 2 : 6, backgroundColor: hidden ? 'transparent' : kindColor(stretch, colors.line) }, grow ? { flex: 1 } : { height: 8 }]} />;
}

/**
 * One dot of the timeline, on a line that runs down the card. The line is thick and coloured through a mute, a hold
 * or a reconnect. A thin strip left of it grades the packet loss until the next dot.
 */
function TimelineRow({ step, before, last }: { step: TimelineStep; before: TimelineStep | null; last: boolean }) {
  return <View style={{ flexDirection: 'row' }}>
    <Text style={{ width: 74, paddingTop: 4, paddingRight: 8, color: colors.muted, fontSize: 12, fontFamily: mono, textAlign: 'right' }}>{step.at}</Text>
    <View style={{ width: 3, backgroundColor: lossColors[step.loss] }} />
    <View style={{ marginLeft: 5, width: 14, alignItems: 'center' }}>
      <RailPiece stretch={before?.stretch ?? null} hidden={before === null} />
      <View style={{ width: 12, height: 12, borderRadius: 6, backgroundColor: kindColor(step.kind, colors.muted) }} />
      <RailPiece stretch={step.stretch} hidden={last} grow /></View>
    <View style={{ flex: 1, paddingLeft: 10, paddingTop: 4, paddingBottom: 14 }}>
      <Text style={{ color: step.kind === 'GOOD' || step.kind === 'BAD' ? kindColor(step.kind, colors.ink) : colors.ink, fontSize: 14, fontWeight: '700' }}>{step.title}</Text>
      {step.detail ? <Text style={{ color: colors.body, fontSize: 12 }}>{step.detail}</Text> : null}</View>
  </View>;
}

function ExplainPart({ title, text }: { title: string; text: string }) {
  return <View><Text style={{ color: colors.muted, fontSize: 12, fontWeight: '700' }}>{title}</Text>
    <Text style={{ marginTop: 2, color: colors.body, fontSize: 14, lineHeight: 20 }}>{text}</Text></View>;
}

/** What one value of the summary is, how it was measured on this call, and how to read it. */
function ExplainDialog({ row, onClose }: { row: SummaryRow; onClose: () => void }) {
  return <Pressable accessible={false} onPress={onClose} style={{ position: 'absolute', top: 0, bottom: 0, left: 0, right: 0, backgroundColor: '#00000052', justifyContent: 'center', padding: 28 }}>
    <Pressable accessible={false} onPress={() => {}} style={{ borderRadius: 28, backgroundColor: colors.white, padding: 24, maxHeight: '80%' }}>
      <Text accessibilityRole="header" style={{ color: colors.ink, fontSize: 18, fontWeight: '700', marginBottom: 16 }}>{row.label}</Text>
      <ScrollView contentContainerStyle={{ gap: 12 }}>
        <Text style={{ color: row.trust === 'NOT_MEASURED' ? colors.muted : toneColors[row.tone], fontSize: 16, fontWeight: '700' }}>{row.value}</Text>
        <ExplainPart title="What it is" text={row.what} />
        {row.trust === 'NOT_MEASURED' ? <ExplainPart title="On this call" text="The provider didn't measure it. That is not a zero. A very short call often has none." />
          : row.how ? <ExplainPart title={row.trust === 'ESTIMATE' ? `On this call · ${row.caution.toLowerCase()}` : 'On this call'} text={row.how} /> : null}
        {row.read ? <ExplainPart title="How to read it" text={`${row.read} A rough guide of this demo, not the provider's.`} /> : null}
        <Text style={{ color: colors.muted, fontSize: 12, fontFamily: mono }}>In the SDK: {row.field}</Text>
      </ScrollView>
      <View style={{ alignItems: 'flex-end', marginTop: 20 }}><Pressable accessibilityRole="button" accessibilityLabel="Close explanation" onPress={onClose} hitSlop={8} style={{ padding: 8 }}>
        <Text style={{ color: colors.blue, fontSize: 14, fontWeight: '700' }}>Close</Text></Pressable></View>
    </Pressable></Pressable>;
}

/** The provider's own numbers, closed until asked for: its JSON with a key on each line, and what each key means. */
function ProviderCard({ stats }: { stats: Record<string, unknown> }) {
  const [open, setOpen] = useState(false);
  return <SummaryCard title="The provider's own numbers" action={open ? 'Hide' : 'Show'} onAction={() => setOpen(!open)}>
    {open ? <>
      <Text selectable style={{ borderRadius: 10, overflow: 'hidden', backgroundColor: colors.paper, padding: 12, color: colors.ink, fontSize: 12, lineHeight: 18, fontFamily: mono }}>
        {JSON.stringify(shortNumbers(stats), null, 4)}</Text>
      <Text style={{ marginTop: 12, color: colors.muted, fontSize: 12, fontWeight: '700' }}>What each key means</Text>
      {providerKeys(stats).map(([key, meaning]) => <View key={key}>
        <Text style={{ marginTop: 8, color: colors.ink, fontSize: 12, fontWeight: '700', fontFamily: mono }}>{key}</Text>
        <Text style={{ color: meaning === null ? colors.muted : colors.body, fontSize: 13, lineHeight: 18 }}>{meaning ?? "Not in the provider's guide."}</Text></View>)}
    </> : <Text style={{ color: colors.muted, fontSize: 13 }}>Numbers only this provider gives. The provider's guide lists them.</Text>}
  </SummaryCard>;
}

/**
 * The summary as the SDK gave it, closed until asked for. Fields shows the object: the main fields first, then its
 * groups, which open on a tap. JSON shows it as an app would send it. Copy gives the whole JSON whatever is open.
 */
function SdkSummaryCard({ summary }: { summary: CallSummaryJson }) {
  const [shown, setShown] = useState(false);
  const [fields, setFields] = useState(true);
  const [open, setOpen] = useState<ReadonlySet<string>>(openAtFirst);
  const toggle = (path: string) => { const next = new Set(open); if (!next.delete(path)) next.add(path); setOpen(next); };
  return <View style={{ borderRadius: 14, backgroundColor: colors.white, paddingHorizontal: 16, paddingVertical: 12 }}>
    <View style={{ flexDirection: 'row', alignItems: 'center' }}>
      <View style={{ flex: 1 }}><Text accessibilityRole="header" style={{ color: colors.ink, fontSize: 15, fontWeight: '700' }}>From the SDK</Text>
        <Text style={{ color: colors.muted, fontSize: 12 }}>{fields ? 'CallSummaryJson, as the app got it' : 'JSON.stringify(summary), ready to send'}</Text></View>
      <CopyAction label="Copy JSON" full text={() => JSON.stringify(summary, null, 4)} />
      <TextAction label={shown ? 'Hide' : 'Show'} onPress={() => setShown(!shown)} />
    </View>
    {shown ? <>
      <View style={{ flexDirection: 'row', alignSelf: 'flex-start', marginTop: 10, marginBottom: 6, borderRadius: 8, backgroundColor: colors.paper }}>
        {([['Fields', true], ['JSON', false]] as const).map(([label, value]) => <Pressable key={label} accessibilityRole="tab" accessibilityState={{ selected: fields === value }}
          onPress={() => setFields(value)} style={{ borderRadius: 8, backgroundColor: fields === value ? colors.blueSoft : 'transparent', paddingHorizontal: 14, paddingVertical: 6 }}>
          <Text style={{ color: fields === value ? colors.blue : colors.muted, fontSize: 12, fontWeight: '700' }}>{label}</Text></Pressable>)}
      </View>
      {summaryLines(summary, fields, open).map((line) => {
        const valueColor = line.absent ? colors.muted : toneColors[line.tone];
        const key = fields || line.plain ? line.key : `${line.key}:${line.group && line.open ? line.array ? ' [' : ' {' : ''}`;
        const warn = line.tone !== 'PLAIN';
        return <Pressable key={line.path} disabled={!line.group} accessibilityRole={line.group ? 'button' : undefined}
          accessibilityLabel={line.group ? `${line.open ? 'Close' : 'Open'} ${line.key}` : undefined} onPress={() => toggle(line.path)}
          style={{ flexDirection: 'row', alignItems: 'center', paddingLeft: line.depth * 14, paddingVertical: 5 }}>
          {line.group ? <Text style={{ width: 16, color: colors.blue, fontSize: 12 }}>{line.open ? '▾' : '▸'}</Text> : null}
          <Text style={[{ color: line.group ? colors.ink : colors.muted, fontSize: 12, lineHeight: 17, fontFamily: mono }, fields && !line.group ? { flex: 0.5 } : { paddingRight: 6 }]}>{key}</Text>
          {line.value !== null ? <Text selectable style={{ flex: fields ? 0.5 : 1, color: line.group ? colors.blue : valueColor, fontSize: 12, lineHeight: 17, fontFamily: mono,
            fontWeight: line.absent ? '400' : '700' }}>{line.value}</Text> : null}
          {line.group && line.value === null ? <View style={{ flex: 1 }} /> : null}
          {line.group && line.hint ? <Text numberOfLines={1} style={{ flexShrink: 1, borderRadius: 50, overflow: 'hidden', backgroundColor: warn ? colors.amberSoft : colors.paper,
            paddingHorizontal: 8, paddingVertical: 2, color: warn ? colors.amber : colors.muted, fontSize: 11 }}>{line.hint}</Text> : null}
        </Pressable>;
      })}
    </> : null}
  </View>;
}

/**
 * A finished call's summary on a page: how it went, its error if it failed, its values in groups, the timeline, and
 * then the SDK's own object, field by field. A tap on a value explains it. Copy takes the summary as JSON.
 */
export function CallSummaryScreen({ summary, onClose }: { summary: CallSummaryJson | null; onClose: () => void }) {
  const insets = useSafeAreaInsets();
  const [explained, setExplained] = useState<SummaryRow | null>(null);
  const close = () => { setExplained(null); onClose(); };
  if (!summary) return <Modal visible={false} />;
  const providerName = providerOfCode(summary.provider)?.name ?? summary.provider;
  const head = summaryHead(summary, providerName);
  const { strong, soft } = outcomeColors[head.outcome];
  const steps = timelineSteps(summary);
  return <Modal visible animationType="slide" onRequestClose={() => explained ? setExplained(null) : close()}>
    <StatusBar barStyle="dark-content" />
    <View style={{ flex: 1, backgroundColor: colors.paper, paddingTop: insets.top, paddingLeft: insets.left, paddingRight: insets.right }}>
      <View style={{ flexDirection: 'row', alignItems: 'center', paddingLeft: 20, paddingRight: 8, paddingTop: 8 }}>
        <Text accessibilityRole="header" style={{ flex: 1, color: colors.ink, fontSize: 20, fontWeight: '700' }}>Call summary</Text>
        <CopyAction text={() => JSON.stringify(summary)} />
        <Pressable accessibilityRole="button" accessibilityLabel="Close" onPress={close} style={{ minHeight: 40, paddingHorizontal: 12, justifyContent: 'center' }}>
          <Text style={{ color: colors.blue, fontSize: 12, fontWeight: '700' }}>Close</Text></Pressable>
      </View>
      <ScrollView contentContainerStyle={{ paddingHorizontal: 16, paddingTop: 12, paddingBottom: 12 + insets.bottom, gap: 12 }}>
        <View style={{ borderRadius: 16, backgroundColor: colors.white, padding: 18, alignItems: 'flex-start' }}>
          <Text style={{ borderRadius: 50, overflow: 'hidden', backgroundColor: soft, paddingHorizontal: 10, paddingVertical: 4, color: strong, fontSize: 12, fontWeight: '700' }}>{head.reason}</Text>
          <Text style={{ marginTop: 10, color: colors.ink, fontSize: 24, fontWeight: '700' }}>{head.title}</Text>
          <Text style={{ marginTop: 2, color: colors.body, fontSize: 14 }}>{head.about}</Text>
          <Text selectable style={{ marginTop: 8, color: colors.muted, fontSize: 12, fontFamily: mono }}>{summary.call_id}</Text>
        </View>
        {summary.error ? <View style={{ borderRadius: 14, backgroundColor: colors.redSoft, padding: 16 }}>
          <Text style={{ color: colors.red, fontSize: 14, fontWeight: '700' }}>{summary.error.code}</Text>
          <Text selectable style={{ marginTop: 4, color: colors.ink, fontSize: 13, lineHeight: 19 }}>{summary.error.message}</Text>
          {summary.error.provider_code ? <Text style={{ marginTop: 6, color: colors.body, fontSize: 12, fontFamily: mono }}>Provider code: {summary.error.provider_code}</Text> : null}
        </View> : null}
        {sections(summary, providerName).map((section) => <SectionCard key={section.title} section={section} onExplain={setExplained} />)}
        {steps.length ? <SummaryCard title="Timeline">
          {steps.map((step, index) => <TimelineRow key={index} step={step} before={steps[index - 1] ?? null} last={index === steps.length - 1} />)}
          <Text style={{ marginTop: 8, color: colors.muted, fontSize: 12, lineHeight: 17 }}>
            Thick line: muted or on hold (amber), reconnecting (red). Thin strip: the packet loss sampled in that stretch. Green is under 3%, amber under 10%, red above.</Text>
        </SummaryCard> : null}
        {summary.provider_stats ? <ProviderCard stats={summary.provider_stats} /> : null}
        <SdkSummaryCard summary={summary} />
      </ScrollView>
      {explained ? <ExplainDialog row={explained} onClose={() => setExplained(null)} /> : null}
    </View>
  </Modal>;
}
