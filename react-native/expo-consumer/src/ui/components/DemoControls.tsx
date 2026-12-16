import type { PropsWithChildren } from 'react';
import { Pressable, StyleSheet, Switch, Text, TextInput, View, type TextInputProps, type ViewStyle } from 'react-native';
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
export function Choice({ label, selected, onPress }: { label: string; selected: boolean; onPress: () => void }) {
  return <Pressable accessibilityRole="button" accessibilityState={{ selected }} onPress={onPress}
    style={[styles.choice, selected && { backgroundColor: colors.blueSoft, borderColor: colors.blue }]}>
    <Text style={{ color: selected ? colors.blue : colors.body, fontSize: 12, fontWeight: selected ? '700' : '500' }}>{label}</Text>
  </Pressable>;
}
export function Field({ label, ...props }: TextInputProps & { label: string }) {
  return <View style={{ gap: 6 }}><Text style={{ color: colors.body, fontSize: 13, fontWeight: '500' }}>{label}</Text>
    <TextInput accessibilityLabel={label} placeholderTextColor={colors.muted} autoCapitalize="none" autoCorrect={false} {...props}
      style={[styles.input, props.multiline && { minHeight: 80, textAlignVertical: 'top', fontFamily: mono, fontSize: 12 }, props.style]} /></View>;
}
export function ToggleRow({ label, value, onChange, detail }: { label: string; value: boolean; onChange: (value: boolean) => void; detail?: string }) {
  return <View><View style={layout.row}><Text style={[layout.body, layout.grow]}>{label}</Text>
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
  choice: { minHeight: 40, borderRadius: 10, borderWidth: 1, borderColor: colors.line, paddingHorizontal: 12, paddingVertical: 10, justifyContent: 'center' },
  input: { minHeight: 50, borderWidth: 1, borderColor: colors.line, backgroundColor: colors.white, borderRadius: 12, padding: 12, color: colors.ink, fontSize: 14 },
  code: { backgroundColor: colors.navy, padding: 12, borderRadius: 12 },
});
