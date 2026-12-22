import { Pressable, Text, View } from 'react-native';
import { BACKEND_MODES } from '../../data/DemoSettings';
import { demoSession, setupController } from '../../sdk/CallingSetup';
import { useDemo } from '../CallingDemoContext';
import { colors, layout } from '../theme/DemoTheme';
import { ActionButton, Card, Choice, Heading } from '../components/DemoControls';
import { Avatar } from '../components/Avatar';
import { AddUserCard } from '../components/AddUserCard';

export function UsersScreen() {
  const vm = useDemo();
  return <View style={layout.page}><Card><Heading title="Provider" detail="Both phones must use the same one." />
    <View style={layout.wrap}>{BACKEND_MODES.map(([mode, name]) =>
      <Choice key={mode} label={name} selected={vm.setup.backendMode === mode} onPress={() => setupController.changeMode(mode)} />)}</View></Card>
    {demoSession.users.list().map((user) => {
      return <View key={user.id} style={{ backgroundColor: colors.white, borderWidth: 1, borderColor: colors.line, borderRadius: 18, padding: 18, gap: 8 }}>
        <Pressable accessibilityRole="button" accessibilityLabel={`Connect as ${user.name}, ${user.id}`} onPress={() => { void setupController.selectUser(user.id); }} style={layout.row}>
          <Avatar name={user.name} /><View style={layout.grow}><Text style={layout.title}>{user.name} · {user.id}</Text>
            <Text style={layout.muted}>Connect as this user</Text></View><Text style={{ color: colors.blue, fontSize: 28 }}>›</Text></Pressable>
        {demoSession.users.isAdded(user.id) ? <ActionButton label={`Remove ${user.name}`} compact secondary
          onPress={() => { void vm.run('Remove user', () => setupController.removeUser(user.id)); }} /> : null}
      </View>;
    })}<AddUserCard /><View style={{ backgroundColor: colors.blueSoft, borderRadius: 18, padding: 20, gap: 12 }}>
      <Text style={{ color: colors.blue, fontSize: 12, fontWeight: '700' }}>TRY A CALL</Text>
      {['Choose a different user on each phone', 'Review credentials and connect both devices', 'Pick your partner in the lobby and call them'].map((text, index) =>
        <View key={text} style={layout.row}><Text style={{ color: colors.blue, fontWeight: '700' }}>{index + 1}</Text><Text style={[layout.body, layout.grow]}>{text}</Text></View>)}
    </View></View>;
}
