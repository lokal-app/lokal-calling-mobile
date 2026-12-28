import { ActivityIndicator, Text, View } from 'react-native';
import { callController } from '../../sdk/CallingSetup';
import { useDemo } from '../CallingDemoContext';
import { ActionButton, Card, Heading } from '../components/DemoControls';
import { colors, layout } from '../theme/DemoTheme';

export function ConnectingScreen() {
  const vm = useDemo();
  return <View style={layout.page}><Card><ActivityIndicator size="large" color={colors.blue} />
    <Heading title="Connecting your device" detail={`The SDK is signing in to ${vm.providers.map((row) => row.name).join(' and ') || vm.provider.name}. You can cancel while it waits.`} />
    <Text style={layout.muted}>{vm.connection.state.toLowerCase()}</Text>
    <ActionButton label="Cancel connection" secondary onPress={() => { void vm.run('Cancel connection', callController.disconnect); }} />
  </Card></View>;
}
