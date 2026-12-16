import { useState } from 'react';
import { Text, View } from 'react-native';
import { callController, demoSession } from '../../sdk/CallingSetup';
import { useDemo } from '../CallingDemoContext';
import { ActionButton, Card, Choice, Heading } from '../components/DemoControls';
import { Avatar } from '../components/Avatar';
import { AddUserCard } from '../components/AddUserCard';
import { layout } from '../theme/DemoTheme';

export function LobbyScreen() {
  const vm = useDemo();
  const [adding, setAdding] = useState(false);
  const name = demoSession.users.nameOf(vm.setup.partnerId);
  return <View style={layout.page}><Card><Heading title="Your test partner" detail="Call them from here. The other phone connects as this user." />
    <View style={layout.row}><Avatar name={name} /><View style={layout.grow}><Text style={layout.title}>{name} · {vm.setup.partnerId}</Text>
      <Text style={layout.muted}>{vm.connection.state === 'CONNECTED' ? 'Ready to call' : 'Reconnecting: a call waits for it'}</Text></View></View>
    <View style={layout.wrap}>{demoSession.users.list().filter((user) => user.id !== vm.setup.userId).map((user) =>
      <Choice key={user.id} label={`${user.name} · ${user.id}`} selected={user.id === vm.setup.partnerId} onPress={() => demoSession.choosePartner(user.id)} />)}
      <Choice label="+ New user" selected={adding} onPress={() => setAdding(!adding)} /></View>
    <ActionButton label="Start audio call" disabled={vm.ongoing || !['CONNECTED', 'RECONNECTING', 'CONNECTING'].includes(vm.connection.state)}
      onPress={() => { void vm.run('call()', callController.call); }} /></Card>
    {adding ? <AddUserCard onAdded={(id) => { demoSession.choosePartner(id); setAdding(false); }} /> : null}
    {vm.connection.error ? <Text style={layout.error}>{vm.connection.error.message}</Text> : null}
  </View>;
}
