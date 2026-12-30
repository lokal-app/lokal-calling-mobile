import type { PropsWithChildren } from 'react';
import { Pressable, StyleSheet, Switch, Text, View, type ViewStyle } from 'react-native';
import { colors, layout, mono } from '../theme/DemoTheme';
import { displayJson } from '../../presentation/CallPresentation';

export function Card({ children, style }: PropsWithChildren<{ style?: ViewStyle }>) { return <View style={[styles.card, style]}>{children}</View>; }
export function Heading({ title, detail }: { title: string; detail?: string }) {
  return <View style={{ gap: 4 }}><Text style={layout.title}>{title}</Text>{detail ? <Text style={layout.muted}>{detail}</Text> : null}</View>;
}
export function ActionButton({ label, onPress, secondary = false, danger = false, disabled = false, compact = false }:
  { label: string; onPress: () => void; secondary?: boolean; danger?: boolean; disabled?: boolean; compact?: boolean }) {
  return <Pressable accessibilityRole="button" accessibilityLabel={label} accessibilityState={{ disabled }} disabled={disabled} onPress={onPress}
    style={({ pressed }) => [styles.button, secondary && styles.secondary, danger && { backgroundColor: colors.red },
      compact && { minHeight: 40, paddingVertical: 8 }, { opacity: disabled ? 0.4 : pressed ? 0.7 : 1 }]}>
    <Text style={[styles.buttonText, secondary && { color: colors.blue }]}>{label}</Text>
  </Pressable>;
}
/** A title and one line of explanation, with an optional action on the right. */
export function SectionHeading({ title, copy, trailing }: { title: string; copy: string; trailing?: React.ReactNode }) {
  return <View style={{ flexDirection: 'row', alignItems: 'flex-start', gap: 12 }}>
    <View style={{ flex: 1 }}><Text accessibilityRole="header" style={{ color: colors.ink, fontSize: 18, lineHeight: 23, fontWeight: '700' }}>{title}</Text>
      <Text style={{ marginTop: 4, color: colors.muted, fontSize: 13, lineHeight: 19 }}>{copy}</Text></View>
    {trailing}</View>;
}
/** A small blue text button, such as Clear or Show raw. */
export function TextAction({ label, onPress, name }: { label: string; onPress: () => void; name?: string }) {
  return <Pressable accessibilityRole="button" accessibilityLabel={name ?? label} onPress={onPress} style={{ minHeight: 40, paddingVertical: 10, paddingHorizontal: 8, justifyContent: 'center' }}>
    <Text style={{ color: colors.blue, fontSize: 12, fontWeight: '700' }}>{label}</Text></Pressable>;
}
/** A filter: filled blue when chosen. With [alert] it is red. */
export function FilterPill({ label, selected, onPress, alert = false }: { label: string; selected: boolean; onPress: () => void; alert?: boolean }) {
  const strong = alert ? colors.red : colors.blue;
  return <Pressable accessibilityRole="button" accessibilityState={{ selected }} onPress={onPress}
    style={{ borderRadius: 99, backgroundColor: selected ? strong : alert ? colors.redSoft : colors.blueSoft, paddingHorizontal: 12, paddingVertical: 7 }}>
    <Text style={{ color: selected ? colors.white : strong, fontSize: 12, fontWeight: '700' }}>{label}</Text></Pressable>;
}
/** A button 48 tall that shares its row. [name] is what a screen reader and the test driver call it. */
export function DemoButton({ label, onPress, secondary = false, name, disabled = false, wide = false }:
  { label: string; onPress: () => void; secondary?: boolean; name?: string; disabled?: boolean; wide?: boolean }) {
  return <Pressable accessibilityRole="button" accessibilityLabel={name ?? label} accessibilityState={{ disabled }} disabled={disabled} onPress={onPress}
    style={({ pressed }) => [{ minHeight: 48, borderRadius: 12, alignItems: 'center', justifyContent: 'center', paddingHorizontal: 12, opacity: pressed ? 0.7 : 1 },
      wide ? { alignSelf: 'stretch' } : { flex: 1 },
      disabled ? { backgroundColor: '#EEF1F5' } : secondary ? { backgroundColor: colors.blueSoft, borderWidth: 1, borderColor: colors.blueBorder } : { backgroundColor: colors.blue }]}>
    <Text style={{ color: disabled ? '#98A2B3' : secondary ? '#274786' : colors.white, fontSize: 14, fontWeight: '700' }}>{label}</Text></Pressable>;
}
/** A small rounded label. The word carries the meaning; the colour repeats it. */
export function StatusChip({ label, tone = 'neutral' }: { label: string; tone?: keyof typeof tones }) {
  return <Text style={{ borderRadius: 99, overflow: 'hidden', backgroundColor: tones[tone][0], paddingHorizontal: 9, paddingVertical: 5, color: tones[tone][1], fontSize: 11, fontWeight: '700' }}>{label}</Text>;
}
/** Each tone's soft background and strong text colour. */
export const tones = { good: [colors.greenSoft, colors.green], info: [colors.blueSoft, colors.blue], warn: [colors.amberSoft, colors.amber],
  bad: [colors.redSoft, colors.red], neutral: ['#EEF1F5', colors.muted] } as const;
/**
 * A chip that is picked or not: lilac when picked, outlined when not, as the Compose demo's filter chips are.
 * `check` puts a tick before a picked chip's label. `size` is the label's.
 */
export function Choice({ label, selected, onPress, check = false, size = 12, role = 'button', name }:
  { label: string; selected: boolean; onPress: () => void; check?: boolean; size?: number; role?: 'button' | 'checkbox'; name?: string }) {
  return <Pressable accessibilityRole={role} accessibilityLabel={name ?? label} accessibilityState={role === 'checkbox' ? { checked: selected } : { selected }} onPress={onPress} hitSlop={8}
    style={[styles.choice, check && selected && { paddingLeft: 8 }, selected && { backgroundColor: colors.lilac, borderColor: colors.lilac }]}>
    {check && selected ? <Text style={{ color: colors.ink, fontSize: 13, fontWeight: '700' }}>✓</Text> : null}
    <Text style={{ color: selected ? colors.onLilac : colors.chipText, fontSize: size, fontWeight: '500' }}>{label}</Text>
  </Pressable>;
}
/** A switch with its label. `large` is the credentials screen's size, with rows 48 high; the Inspector's is smaller. */
export function ToggleRow({ label, value, onChange, detail, large = false }: { label: string; value: boolean; onChange: (value: boolean) => void; detail?: string; large?: boolean }) {
  return <View><View style={[layout.row, large && { minHeight: 48 }]}><Text style={[large ? { fontSize: 16, lineHeight: 24, color: colors.ink } : layout.body, layout.grow]}>{label}</Text>
    <Switch accessibilityLabel={label} value={value} onValueChange={onChange} trackColor={{ true: colors.blue, false: colors.line }} /></View>
    {detail ? <Text style={layout.muted}>{detail}</Text> : null}</View>;
}
export function CodeBlock({ value }: { value: unknown }) {
  return <View style={styles.code}><Text selectable style={{ color: colors.code, fontFamily: mono, fontSize: 11, lineHeight: 17 }}>{displayJson(value)}</Text></View>;
}
export function Badge({ label, tone = 'neutral' }: { label: string; tone?: 'good' | 'info' | 'warn' | 'bad' | 'neutral' }) {
  const palette = { good: [colors.greenSoft, colors.green], info: [colors.blueSoft, colors.blue], warn: [colors.amberSoft, colors.amber],
    bad: [colors.redSoft, colors.red], neutral: ['#EEF1F5', colors.muted] }[tone];
  return <View style={{ alignSelf: 'flex-start', borderRadius: 99, paddingHorizontal: 10, paddingVertical: 6, backgroundColor: palette[0] }}>
    <Text style={{ fontSize: 11, fontWeight: '600', color: palette[1] }}>{label}</Text></View>;
}
const styles = StyleSheet.create({
  card: { backgroundColor: colors.white, borderColor: colors.line, borderWidth: 1, borderRadius: 18, padding: 18, gap: 12 },
  button: { minHeight: 52, borderRadius: 12, alignItems: 'center', justifyContent: 'center', backgroundColor: colors.blue, padding: 14 },
  buttonText: { fontSize: 14, fontWeight: '700', color: colors.white },
  secondary: { backgroundColor: colors.white, borderColor: colors.blueBorder, borderWidth: 1 },
  choice: { minHeight: 32, borderRadius: 8, borderWidth: 1, borderColor: colors.chipLine, paddingHorizontal: 16, paddingVertical: 4, flexDirection: 'row', alignItems: 'center', gap: 8 },
  code: { backgroundColor: colors.navy, padding: 12, borderRadius: 9 },
});
