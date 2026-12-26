import { useState } from 'react';
import { Pressable, ScrollView, Text, View, type StyleProp, type ViewStyle } from 'react-native';
import Svg, { Circle, G, Line, Path, Rect } from 'react-native-svg';
import { useLiveCallQuality, useLiveProviderStats, type CallQualityJson, type NetworkQuality } from '@lokal-dev/react-native-calling';
import { liveFacts, liveProviderNumbers, noteText, theirTalkText, type LiveLog } from '../../presentation/LiveCallLog';
import { LIVE_RANGES, agoText, gradeText, millisShort, pointAt, rounded, type LivePoint, type LiveRange } from '../../presentation/LiveStats';
import { colors, mono } from '../theme/DemoTheme';

// The same colours as the Compose demo's live stats.
const GOOD_DOT = '#2ECC8A', FAIR_DOT = '#FFC14D', POOR_DOT = '#FF6B5E';
const LINE_BLUE = '#7FB0FF', LINE_GREEN = '#5DCAA5', LINE_CORAL = '#F0997B', LINE_AMBER = '#FFD58A';
const LEGEND_WIDTH = 88, READING_WIDTH = 76;

function dotColor(grade: NetworkQuality | null | undefined): string {
  return grade === 'EXCELLENT' ? GOOD_DOT : grade === 'GOOD' ? FAIR_DOT : grade === 'POOR' ? POOR_DOT : colors.onNavyMuted;
}

/**
 * The call right now, from `LokalCalling.liveCallQuality()`: a dot for the network, the delay and the loss. A tap
 * opens the sheet. Not shown until the provider measured something. [trouble] says what is wrong with the
 * connection, as while reconnecting: it takes the place of the numbers, which are stale then.
 */
export function LiveStatsPill({ trouble, onOpen, style }: { trouble: string | null; onOpen: () => void; style?: StyleProp<ViewStyle> }) {
  const quality = useLiveCallQuality();
  if (!quality) return null;
  const parts = trouble !== null ? [] : [
    quality.round_trip_millis?.latest == null ? null : `${rounded(quality.round_trip_millis.latest)} ms`,
    quality.downlink_loss_percent?.latest == null ? null : `${rounded(quality.downlink_loss_percent.latest)}% loss`,
  ].filter((part): part is string => part !== null);
  return <Pressable accessibilityRole="button" accessibilityLabel="Live stats" onPress={onOpen}
    style={[{ flexDirection: 'row', alignItems: 'center', gap: 8, borderRadius: 50, backgroundColor: colors.navyRaised, paddingHorizontal: 14, paddingVertical: 5 }, style]}>
    <View style={{ width: 10, height: 10, borderRadius: 5, backgroundColor: trouble !== null ? POOR_DOT : dotColor(quality.network_quality) }} />
    <Text style={{ color: colors.white, fontSize: 13, fontWeight: '700' }}>{trouble ?? gradeText(quality.network_quality)}</Text>
    {parts.map((part) => <Text key={part} numberOfLines={1} style={{ color: colors.onNavy, fontSize: 13 }}>{part}</Text>)}
    <Text style={{ color: colors.onNavyMuted, fontSize: 12 }}>▾</Text>
  </Pressable>;
}

type Series = { color: string; label: string; value: (point: LivePoint) => number | null };

function LegendEntry({ color, label }: { color: string; label: string }) {
  return <View style={{ flexDirection: 'row', alignItems: 'center' }}>
    <View style={{ width: 8, height: 8, borderRadius: 4, backgroundColor: color }} />
    <Text numberOfLines={1} ellipsizeMode="clip" style={{ flex: 1, marginLeft: 4, color: colors.onNavyMuted, fontSize: 10, lineHeight: 12 }}>{label}</Text></View>;
}

/** A box that tells where along its width a finger is, from 0 to 1, and null when it lifts. */
function ScrubArea({ height, label, onScrub, children }: { height: number; label: string; onScrub?: (at: number | null) => void; children: (width: number) => React.ReactNode }) {
  const [width, setWidth] = useState(0);
  const at = (x: number) => onScrub?.(width > 0 ? Math.min(1, Math.max(0, x / width)) : null);
  return <View accessible accessibilityLabel={label} onLayout={(event) => setWidth(event.nativeEvent.layout.width)}
    onStartShouldSetResponder={() => onScrub !== undefined} onMoveShouldSetResponder={() => onScrub !== undefined} onResponderTerminationRequest={() => false}
    onResponderGrant={(event) => at(event.nativeEvent.locationX)} onResponderMove={(event) => at(event.nativeEvent.locationX)}
    onResponderRelease={() => onScrub?.(null)} onResponderTerminate={() => onScrub?.(null)}
    style={{ flex: 1, height, borderRadius: 6, backgroundColor: colors.navy, overflow: 'hidden' }}>
    {width > 0 ? <View pointerEvents="none"><Svg width={width} height={height}>{children(width)}</Svg></View> : null}
  </View>;
}

/** One number over the last [windowMillis]. [reading] is its value at the shown moment. */
function Graph({ name, points, windowMillis, scrub, onScrub, series, reading }:
  { name: string; points: LivePoint[]; windowMillis: number; scrub: number | null; onScrub: (at: number | null) => void; series: Series[]; reading: string | null }) {
  const height = 40;
  const end = points[points.length - 1]?.atMillis ?? null;
  const values = series.flatMap((one) => points.map(one.value).filter((value): value is number => value !== null));
  const top = Math.max(0, ...values) > 0 ? Math.max(...values) : 1;
  return <View style={{ flexDirection: 'row', alignItems: 'center', marginTop: 10 }}>
    <View style={{ width: LEGEND_WIDTH }}><Text style={{ color: colors.onNavy, fontSize: 12, fontWeight: '700' }}>{name}</Text>
      {series.map((one) => <LegendEntry key={one.label} color={one.color} label={one.label} />)}</View>
    <ScrubArea height={height} label={`${name} graph`} onScrub={onScrub}>{(width) => {
      if (end === null) return null;
      const x = (at: number) => width * (1 - (end - at) / windowMillis);
      const y = (value: number) => height - 3 - (height - 6) * (value / top);
      return <>{series.map((one) => {
        let path = '';
        let drawing = false;
        for (const point of points) {
          const value = one.value(point);
          // A gap where nothing was measured, not a line to zero.
          if (value === null) { drawing = false; continue; }
          path += `${drawing ? 'L' : 'M'}${x(point.atMillis).toFixed(1)} ${y(value).toFixed(1)} `;
          drawing = true;
        }
        const last = points[points.length - 1];
        const lastValue = last ? one.value(last) : null;
        return <G key={one.label}>{path ? <Path d={path} stroke={one.color} strokeWidth={2} fill="none" /> : null}
          {last && lastValue !== null ? <Circle cx={x(last.atMillis)} cy={y(lastValue)} r={3} fill={one.color} /> : null}</G>;
      })}
      {scrub !== null ? <Line x1={width * scrub} y1={0} x2={width * scrub} y2={height} stroke="#FFFFFF" strokeOpacity={0.7} strokeWidth={1} /> : null}</>;
    }}</ScrubArea>
    <Text numberOfLines={1} style={{ width: READING_WIDTH, paddingLeft: 8, color: colors.white, fontSize: 12, fontWeight: '700', textAlign: 'right' }}>{reading ?? '–'}</Text>
  </View>;
}

/**
 * Along the same stretch: when each person spoke, and the events. Red: reconnecting, or no sound arriving from the
 * other person. Amber: muted or on hold.
 */
function Strips({ points, windowMillis, scrub }: { points: LivePoint[]; windowMillis: number; scrub: number | null }) {
  const height = 48;
  const end = points[points.length - 1]?.atMillis ?? null;
  return <View style={{ flexDirection: 'row', alignItems: 'center', marginTop: 10 }}>
    <View style={{ width: LEGEND_WIDTH }}><Text style={{ color: colors.onNavy, fontSize: 12, fontWeight: '700' }}>Speaking</Text>
      <LegendEntry color={LINE_BLUE} label="you" /><LegendEntry color={LINE_GREEN} label="they" />
      <LegendEntry color={FAIR_DOT} label="muted, held" /><LegendEntry color={POOR_DOT} label="reconnecting, no sound" /></View>
    <ScrubArea height={height} label="Speaking strips">{(width) => {
      if (end === null) return null;
      const x = (at: number) => width * (1 - (end - at) / windowMillis);
      const band = height / 3;
      const bars: React.ReactNode[] = [];
      // Each point covers the stretch since the one before it.
      points.slice(1).forEach((point, index) => {
        const from = Math.max(0, x(points[index].atMillis));
        const span = x(point.atMillis) - from;
        if (span <= 0) return;
        const fill = (row: number, color: string) => bars.push(<Rect key={`${index}-${row}`} x={from} y={band * row + 1} width={span} height={band - 2} fill={color} />);
        if (point.localSpeaking) fill(0, LINE_BLUE);
        if (point.remoteSpeaking) fill(1, LINE_GREEN);
        if (point.reconnecting || point.noSoundArriving) fill(2, POOR_DOT); else if (point.muted || point.held) fill(2, FAIR_DOT);
      });
      return <>{bars}{scrub !== null ? <Line x1={width * scrub} y1={0} x2={width * scrub} y2={height} stroke="#FFFFFF" strokeOpacity={0.7} strokeWidth={1} /> : null}</>;
    }}</ScrubArea>
    <View style={{ width: READING_WIDTH }} />
  </View>;
}

function SpeakingChip({ who, speaking, color }: { who: string; speaking: boolean; color: string }) {
  return <Text style={{ borderRadius: 8, overflow: 'hidden', backgroundColor: speaking ? `${color}40` : colors.navy, paddingHorizontal: 8, paddingVertical: 3,
    color: speaking ? colors.white : colors.onNavyMuted, fontSize: 12 }}>{who} · {speaking ? 'speaking' : 'quiet'}</Text>;
}

/** Who is speaking at the shown moment, and each person's share of the talk so far. */
function TalkShare({ quality, shown }: { quality: CallQualityJson | null; shown: LivePoint | null }) {
  const mine = quality?.local_talk_millis ?? 0;
  const theirs = quality?.remote_talk_millis ?? 0;
  const their = theirTalkText(theirs, quality?.notes ?? []);
  return <>
    <View style={{ flexDirection: 'row', gap: 8, marginTop: 12 }}>
      <SpeakingChip who="You" speaking={shown?.localSpeaking === true} color={LINE_BLUE} />
      {shown?.noSoundArriving ? <Text style={{ borderRadius: 8, overflow: 'hidden', backgroundColor: `${POOR_DOT}40`, paddingHorizontal: 8, paddingVertical: 3, color: colors.white, fontSize: 12 }}>
        They · no sound arriving</Text> : <SpeakingChip who="They" speaking={shown?.remoteSpeaking === true} color={LINE_GREEN} />}
    </View>
    {mine + theirs > 0 ? <View style={{ flexDirection: 'row', marginTop: 8, height: 6, borderRadius: 3, overflow: 'hidden' }}>
      {mine > 0 ? <View style={{ flex: mine, backgroundColor: LINE_BLUE }} /> : null}
      {theirs > 0 ? <View style={{ flex: theirs, backgroundColor: LINE_GREEN }} /> : null}</View> : null}
    <View style={{ flexDirection: 'row', marginTop: 4 }}>
      <Text style={{ flex: 1, color: colors.onNavyMuted, fontSize: 12 }}>You {millisShort(mine)}</Text>
      {/* The notes say how far to trust it: a guess from volume, or the server's word. */}
      <Text style={{ color: colors.onNavyMuted, fontSize: 12 }}>They {their.charAt(0).toLowerCase() + their.slice(1)}</Text>
    </View>
  </>;
}

function SectionTitle({ text }: { text: string }) {
  return <Text accessibilityRole="header" style={{ marginTop: 16, marginBottom: 2, color: colors.onNavy, fontSize: 13, fontWeight: '700' }}>{text}</Text>;
}

function FactRow({ label, value, valueColor = colors.white, labelWidth = 128, monoLabel = false }:
  { label: string; value: string; valueColor?: string; labelWidth?: number; monoLabel?: boolean }) {
  return <View style={{ flexDirection: 'row', marginTop: 4 }}>
    <Text style={{ width: labelWidth, color: colors.onNavyMuted, fontSize: 12, fontFamily: monoLabel ? mono : undefined }}>{label}</Text>
    <Text style={{ flex: 1, color: valueColor, fontSize: 12, fontWeight: '700' }}>{value}</Text></View>;
}

/** Below the graphs: the call so far in rows, its log, the notes on its numbers and the provider's own numbers. */
function Details({ provider, quality, log }: { provider: string; quality: CallQualityJson | null; log: LiveLog }) {
  const numbers = liveProviderNumbers(useLiveProviderStats());
  return <>
    <SectionTitle text="This call so far" />
    {liveFacts(log, quality).map((fact) => <FactRow key={fact.label} label={fact.label} value={fact.value} valueColor={fact.bad ? LINE_CORAL : colors.white} />)}
    {(quality?.notes ?? []).map((note) => <Text key={note} style={{ marginTop: 4, color: colors.onNavyMuted, fontSize: 11, lineHeight: 14 }}>· {noteText(note)}</Text>)}
    <SectionTitle text="Call log" />
    {/* The newest first, so it shows without scrolling. */}
    {[...log.entries].reverse().map((entry, index) => <FactRow key={`${entry.atMillis}-${index}`} label={millisShort(entry.atMillis)} value={entry.text}
      valueColor={entry.bad ? LINE_CORAL : colors.white} labelWidth={76} />)}
    <SectionTitle text={`${provider}'s own numbers so far`} />
    {numbers.length === 0 ? <Text style={{ marginTop: 4, color: colors.onNavyMuted, fontSize: 12 }}>None yet.</Text> : null}
    {numbers.map((number) => <View key={number.key}>
      <FactRow label={number.key} value={number.value} labelWidth={170} monoLabel />
      {number.meaning ? <Text style={{ marginBottom: 2, color: colors.onNavyMuted, fontSize: 10, lineHeight: 13 }}>{number.meaning}</Text> : null}</View>)}
  </>;
}

/**
 * The last minutes of the call, over the bottom of the call screen: who is speaking, and graphs of the delay, the
 * loss and the bitrate. Pressing a graph shows every graph's value at that moment.
 */
export function LiveStatsSheet({ provider, trouble, points: all, log, onClose, maxHeight, bottomInset }:
  { provider: string; trouble: string | null; points: LivePoint[]; log: LiveLog; onClose: () => void; maxHeight: number; bottomInset: number }) {
  const quality = useLiveCallQuality();
  const [range, setRange] = useState<LiveRange>(LIVE_RANGES[0]);
  // Where the finger is, from 0 (the start of the chosen range) to 1 (now), and null when nothing is pressed.
  const [scrub, setScrub] = useState<number | null>(null);
  const last = all[all.length - 1];
  const points = last ? all.filter((point) => last.atMillis - point.atMillis <= range.millis) : all;
  const shown = scrub !== null ? pointAt(points, scrub, range.millis) : points[points.length - 1] ?? null;
  // A stored point tells its own grade, even when it has none.
  const grade = shown ? shown.grade : quality?.network_quality ?? null;
  // While a graph is pressed the header tells that moment, not now.
  const now = scrub === null ? trouble : null;
  // A dash keeps each value on its own side when only one way was measured.
  const both = (values: (number | null)[], text: (value: number) => string) =>
    values.some((value) => value !== null) ? values.map((value) => value === null ? '–' : text(value)).join(' / ') : null;
  return <ScrollView scrollEnabled={scrub === null} style={{ maxHeight, borderTopLeftRadius: 20, borderTopRightRadius: 20, backgroundColor: colors.navyRaised }}
    contentContainerStyle={{ paddingHorizontal: 18, paddingTop: 14, paddingBottom: 14 + bottomInset }}>
    <View style={{ flexDirection: 'row', alignItems: 'center' }}>
      <View style={{ width: 10, height: 10, borderRadius: 5, backgroundColor: now !== null ? POOR_DOT : dotColor(grade) }} />
      <Text style={{ flex: 1, marginLeft: 8, color: colors.white, fontSize: 15, fontWeight: '700' }}>{now ?? `${gradeText(grade)} network`}</Text>
      <Text style={{ color: colors.onNavyMuted, fontSize: 12 }}>{scrub !== null && shown ? agoText(points, shown) : provider}</Text>
      <Pressable accessibilityRole="button" accessibilityLabel="Close" onPress={onClose} hitSlop={8} style={{ marginLeft: 12, padding: 4 }}>
        <Text style={{ color: colors.onNavy, fontSize: 13, fontWeight: '700' }}>Close</Text></Pressable>
    </View>
    <TalkShare quality={quality} shown={shown} />
    <View style={{ flexDirection: 'row', alignItems: 'center', gap: 6, marginTop: 10 }}>
      <Text style={{ color: colors.onNavyMuted, fontSize: 12 }}>Showing the last</Text>
      {LIVE_RANGES.map((choice) => <Pressable key={choice.label} accessibilityRole="button" accessibilityState={{ selected: choice === range }}
        onPress={() => { setRange(choice); setScrub(null); }}
        style={{ borderRadius: 50, backgroundColor: choice === range ? `${LINE_BLUE}4D` : colors.navy, paddingHorizontal: 10, paddingVertical: 4 }}>
        <Text style={{ color: choice === range ? colors.white : colors.onNavyMuted, fontSize: 12, fontWeight: '700' }}>{choice.label}</Text></Pressable>)}
    </View>
    <Graph name="Delay" points={points} windowMillis={range.millis} scrub={scrub} onScrub={setScrub}
      series={[{ color: LINE_BLUE, label: 'to the server', value: (point) => point.delayMillis }]}
      reading={shown?.delayMillis == null ? null : `${rounded(shown.delayMillis)} ms`} />
    <Graph name="Loss" points={points} windowMillis={range.millis} scrub={scrub} onScrub={setScrub}
      series={[{ color: LINE_CORAL, label: 'sending', value: (point) => point.lossSending },
        { color: LINE_AMBER, label: quality?.notes.includes('RECEIVE_LOSS_INCLUDES_SENDER') ? 'receiving, with their network' : 'receiving', value: (point) => point.lossReceiving }]}
      reading={shown ? both([shown.lossSending, shown.lossReceiving], (value) => `${rounded(value)}%`) : null} />
    <Graph name="Bitrate" points={points} windowMillis={range.millis} scrub={scrub} onScrub={setScrub}
      series={[{ color: LINE_BLUE, label: 'up, kbps', value: (point) => point.kbpsUp }, { color: LINE_GREEN, label: 'down, kbps', value: (point) => point.kbpsDown }]}
      reading={shown ? both([shown.kbpsUp, shown.kbpsDown], rounded) : null} />
    <Strips points={points} windowMillis={range.millis} scrub={scrub} />
    <Text style={{ marginTop: 10, color: colors.onNavyMuted, fontSize: 12 }}>Press a graph to read a moment.</Text>
    <Details provider={provider} quality={quality} log={log} />
  </ScrollView>;
}
