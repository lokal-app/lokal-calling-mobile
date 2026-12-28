import { useState } from 'react';
import { ScrollView, View } from 'react-native';
import { Choice, DemoButton } from './DemoControls';
import { OutlinedField } from './OutlinedField';
import { colors } from '../theme/DemoTheme';

/**
 * Token lifetime choices, and Custom, which takes whole minutes. `value` is in seconds. `same` adds "as the first
 * token", which is null. `surface` is the colour behind them, for the Custom field.
 */
export function LifetimeChips({ value, onChange, same = false, surface = colors.paper }:
  { value: number | null; onChange: (value: number | null) => void; same?: boolean; surface?: string }) {
  const [editing, setEditing] = useState(false);
  const [minutes, setMinutes] = useState('');
  const options: [number | null, string][] = [...(same ? [[null, 'As the first token'] as [null, string]] : []), [3600, '1 hour'], [300, '5 min'], [120, '2 min'], [60, '1 min']];
  const custom = !options.some(([seconds]) => seconds === value);
  const count = Number(minutes);
  return <View><ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ gap: 8, paddingVertical: 8 }} keyboardShouldPersistTaps="handled">
    {options.map(([seconds, label]) =>
      <Choice key={String(seconds)} label={label} selected={!editing && value === seconds} onPress={() => { setEditing(false); onChange(seconds); }} />)}
    <Choice label={custom && !editing ? `${(value ?? 0) / 60} min` : 'Custom'} selected={editing || custom}
      onPress={() => { setMinutes(custom ? String((value ?? 0) / 60) : ''); setEditing(true); }} /></ScrollView>
    {editing ? <View style={{ gap: 8 }}><OutlinedField label="Minutes (1–1440)" surface={surface} keyboardType="number-pad" value={minutes} onChangeText={(text) => setMinutes(text.replace(/\D/g, '').slice(0, 4))} />
      <DemoButton wide label={minutes ? `Use ${minutes} min` : 'Use'} disabled={!minutes || !Number.isInteger(count) || count < 1 || count > 1440}
        onPress={() => { onChange(count * 60); setEditing(false); }} /></View> : null}</View>;
}
