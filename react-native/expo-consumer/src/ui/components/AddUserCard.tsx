import { useState } from 'react';
import { Text } from 'react-native';
import { demoSession, setupController } from '../../sdk/CallingSetup';
import { ActionButton, Card, Field, Heading } from './DemoControls';
import { layout } from '../theme/DemoTheme';

export function AddUserCard({ onAdded }: { onAdded?: (id: string) => void }) {
  const [id, setId] = useState('');
  const [name, setName] = useState('');
  const [problem, setProblem] = useState('');
  return <Card><Heading title="Add a user" detail="Test users belong to this demo. Use a different user on each phone." />
    <Field label="User ID" value={id} onChangeText={(text) => { setId(text); setProblem(''); }} />
    <Field label="Name (optional)" value={name} onChangeText={setName} />
    {problem ? <Text style={layout.error}>{problem}</Text> : null}
    <ActionButton label="Add user" secondary onPress={() => {
      try {
        demoSession.addUser(id, name);
        if (demoSession.getSnapshot().backendMode === 'agora-strict') void setupController.createUser(id.trim());
        onAdded?.(id.trim()); setId(''); setName('');
      } catch (error) { setProblem(error instanceof Error ? error.message : String(error)); }
    }} /></Card>;
}
