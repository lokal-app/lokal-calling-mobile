import { useState } from 'react';
import { Text, View } from 'react-native';
import { demoSession } from '../../sdk/CallingSetup';
import { useDemo } from '../CallingDemoContext';
import { DemoButton } from './DemoControls';
import { OutlinedField } from './OutlinedField';
import { colors } from '../theme/DemoTheme';

/** Adds a test user, with the first picked provider's note on what it needs. `onAdded` gets the new ID. */
export function AddUserCard({ onAdded }: { onAdded?: (id: string) => void }) {
  const vm = useDemo();
  const [id, setId] = useState('');
  const [name, setName] = useState('');
  const [problem, setProblem] = useState('');
  const note = vm.setup.providers.length > 0 ? vm.provider.newUserNote : '';
  return <View style={{ backgroundColor: colors.white, borderWidth: 1, borderColor: colors.line, borderRadius: 18, padding: 18, gap: 10 }}>
    <Text accessibilityRole="header" style={{ color: colors.ink, fontSize: 16, fontWeight: '700' }}>Add a user</Text>
    <Text style={{ color: colors.muted, fontSize: 13 }}>{note}</Text>
    <OutlinedField label="User ID" surface={colors.white} value={id} onChangeText={(text) => { setId(text); setProblem(''); }} />
    <OutlinedField label="Name (optional)" surface={colors.white} value={name} onChangeText={setName} />
    {problem ? <Text style={{ color: colors.red, fontSize: 13 }}>{problem}</Text> : null}
    <DemoButton wide label="Add user" onPress={() => {
      try {
        demoSession.addUser(id, name);
        onAdded?.(id.trim()); setId(''); setName('');
      } catch (error) { setProblem(error instanceof Error ? error.message : String(error)); }
    }} /></View>;
}
