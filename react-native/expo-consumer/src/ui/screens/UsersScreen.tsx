import { Pressable, Text, View } from 'react-native';
import { BACKEND_MODES } from '../../data/DemoSettings';
import { demoSession, inspector, setupController, timeline } from '../../sdk/CallingSetup';
import { useDemo } from '../CallingDemoContext';
import { colors, layout } from '../theme/DemoTheme';
import { Choice, TextAction } from '../components/DemoControls';
import { Avatar } from '../components/Avatar';
import { AddUserCard } from '../components/AddUserCard';

/**
 * The providers this phone signs in to: each chip is on or off, and a call can use any that is on. The two phones
 * may pick differently, to test a call on a provider one of them lacks.
 */
function ProviderPicker() {
  const vm = useDemo();
  const picked = vm.setup.providers;
  const toggle = (mode: typeof picked[number]) => {
    // Only between connections.
    if (Object.values(vm.connections).some((each) => each.state !== 'DISCONNECTED' && each.state !== 'CLOSED')) {
      inspector.update({ message: 'Disconnect before changing the providers.', messageIsError: false }); return;
    }
    setupController.toggleProvider(mode);
    const now = demoSession.getSnapshot().providers;
    timeline.record('backend', 'providers', now, undefined, { summary: now.join(', ') || 'none', tone: 'good' });
  };
  const first = BACKEND_MODES.find(([mode]) => mode === picked[0]);
  return <View style={{ backgroundColor: colors.white, borderWidth: 1, borderColor: colors.line, borderRadius: 18, padding: 18, gap: 8 }}>
    <Text accessibilityRole="header" style={{ color: colors.ink, fontSize: 16, fontWeight: '700' }}>Providers</Text>
    <Text style={{ color: colors.muted, fontSize: 13 }}>This phone signs in to each one you pick. A call can use any of them.</Text>
    <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 8 }}>{BACKEND_MODES.map(([mode, name]) => {
      const on = picked.includes(mode);
      return <Choice key={mode} role="checkbox" check size={14} label={name} selected={on} onPress={() => toggle(mode)} />;
    })}</View>
    {picked.length === 0 ? <Text style={{ color: colors.red, fontSize: 13 }}>Pick at least one provider.</Text> : null}
    {/* The form on the next screen is one provider's. Say which, and how the other signs in. */}
    {picked.length > 1 && first ? <Text style={{ color: colors.muted, fontSize: 12 }}>
      {first[1]} was picked first, so its credentials are the ones you can edit. The others sign in with tokens the demo makes.</Text> : null}
  </View>;
}

export function UsersScreen() {
  const vm = useDemo();
  // With no provider picked there is nothing to connect to.
  const none = vm.setup.providers.length === 0;
  return <View style={{ padding: 16, gap: 12 }}><View style={{ marginBottom: 4 }}><ProviderPicker /></View>
    {demoSession.users.list().map((user) =>
      <Pressable key={user.id} accessibilityRole="button" accessibilityLabel={`Connect as ${user.name}, ${user.id}`} accessibilityState={{ disabled: none }} disabled={none}
        onPress={() => { void setupController.selectUser(user.id); }}
        style={{ backgroundColor: colors.white, borderWidth: 1, borderColor: colors.line, borderRadius: 18, padding: 18, flexDirection: 'row', alignItems: 'center', gap: 16, opacity: none ? 0.45 : 1 }}>
        <Avatar name={user.name} /><View style={layout.grow}><Text style={{ color: colors.ink, fontSize: 18, fontWeight: '700' }}>{user.name} · {user.id}</Text>
          <Text style={{ marginTop: 4, color: colors.muted, fontSize: 13 }}>Connect as this user</Text></View>
        {demoSession.users.isAdded(user.id) ? <TextAction label="Remove" name={`Remove ${user.name}`}
          onPress={() => { void vm.run('Remove user', () => setupController.removeUser(user.id)); }} /> : null}
        <Text style={{ color: colors.blue, fontSize: 28 }}>›</Text></Pressable>)}
    <AddUserCard /></View>;
}
