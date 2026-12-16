import { useState } from 'react';
import { View, Text } from 'react-native';
import { ActionButton, Choice, Field } from './DemoControls';
import { layout } from '../theme/DemoTheme';

export function LifetimeChips({ value, onChange, same = false }: { value: number | null; onChange: (value: number | null) => void; same?: boolean }) {
  const [editing, setEditing] = useState(false);
  const [minutes, setMinutes] = useState('');
  const options: [number | null, string][] = [...(same ? [[null, 'As the first token'] as [null, string]] : []), [3600, '1 hour'], [300, '5 min'], [120, '2 min'], [60, '1 min']];
  const custom = !options.some(([seconds]) => seconds === value);
  const count = Number(minutes);
  return <View style={{ gap: 8 }}><View style={layout.wrap}>{options.map(([seconds, label]) =>
    <Choice key={String(seconds)} label={label} selected={!editing && value === seconds} onPress={() => { setEditing(false); onChange(seconds); }} />)}
    <Choice label={custom && !editing ? `${(value ?? 0) / 60} min` : 'Custom'} selected={editing || custom}
      onPress={() => { setMinutes(custom ? String((value ?? 0) / 60) : ''); setEditing(true); }} /></View>
    {editing ? <><Field label="Minutes (1–1440)" keyboardType="number-pad" value={minutes} onChangeText={(text) => setMinutes(text.replace(/\D/g, '').slice(0, 4))} />
      <ActionButton label={`Use ${minutes || 'custom'} min`} disabled={!Number.isInteger(count) || count < 1 || count > 1440}
        onPress={() => { onChange(count * 60); setEditing(false); }} secondary compact /></> : null}
    {!same ? <Text style={layout.muted}>Short lifetimes test renewal and expiry. Renewed when the SDK asks.</Text> : null}</View>;
}
