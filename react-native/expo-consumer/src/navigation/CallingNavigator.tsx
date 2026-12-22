import { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, BackHandler, KeyboardAvoidingView, Platform, ScrollView, Text, useWindowDimensions, View } from 'react-native';
import { NavigationContainer, createNavigationContainerRef, useIsFocused, usePreventRemove } from '@react-navigation/native';
import { createNativeStackNavigator, type NativeStackScreenProps } from '@react-navigation/native-stack';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { LokalCalling } from '@lokal-dev/react-native-calling';
import { callController, inspector, setupController } from '../sdk/CallingSetup';
import { useDemo } from '../ui/CallingDemoContext';
import { CallingHeader } from '../ui/components/CallingHeader';
import { UsersScreen } from '../ui/screens/UsersScreen';
import { CredentialsScreen } from '../ui/screens/CredentialsScreen';
import { ConnectingScreen } from '../ui/screens/ConnectingScreen';
import { LobbyScreen } from '../ui/screens/LobbyScreen';
import { ActiveCallScreen } from '../ui/screens/ActiveCallScreen';
import { InspectorSheet, INSPECTOR_PEEK } from '../ui/inspector/InspectorSheet';
import { colors } from '../ui/theme/DemoTheme';
import { backRequest, sessionRoute, type DemoRoute, type DemoRoutes } from './DemoNavigation';

const Stack = createNativeStackNavigator<DemoRoutes>();
const navigationRef = createNavigationContainerRef<DemoRoutes>();
const chains: Record<DemoRoute, DemoRoute[]> = { users: ['users'], credentials: ['users', 'credentials'],
  connecting: ['users', 'credentials', 'connecting'], lobby: ['users', 'credentials', 'lobby'], call: ['users', 'credentials', 'lobby', 'call'] };

function DemoScene({ route, navigation }: NativeStackScreenProps<DemoRoutes, DemoRoute>) {
  const vm = useDemo();
  const focused = useIsFocused();
  const insets = useSafeAreaInsets();
  const dimensions = useWindowDimensions();
  const landscape = !vm.keyboardVisible && dimensions.width > dimensions.height && dimensions.height < 480 && route.name !== 'call';
  const confirming = useRef(false);
  const requestBack = useCallback(() => {
    const action = backRequest(route.name, vm.ongoing, vm.connection.state);
    if (action === 'end-call' || action === 'disconnect') {
      if (confirming.current) return;
      confirming.current = true;
      const callId = vm.call?.callId;
      const wasPreparing = vm.inspection.preparingCall;
      const incoming = vm.state.status.type === 'ongoing' && vm.state.status.phase === 'INCOMING';
      const end = () => {
        confirming.current = false;
        if (action === 'end-call') {
          const call = LokalCalling.currentCall();
          if (wasPreparing && inspector.getSnapshot().preparingCall && call?.state().status.type !== 'ongoing') callController.cancelPreparation();
          else if (call && call.callId === callId && call.state().status.type === 'ongoing') void vm.run('hangup()', () => call.hangup(), callId);
        } else if (LokalCalling.connections()[vm.provider.code]?.state === 'CONNECTED') void vm.run(`disconnect(${vm.provider.code})`, callController.disconnect);
      };
      Alert.alert(action === 'disconnect' ? 'Disconnect this device?' : incoming ? 'Decline this call?' : 'End this call?',
        action === 'disconnect' ? 'This device will stop receiving calls until you connect again.' : 'Going back ends the current call.',
        [{ text: 'Stay', style: 'cancel', onPress: () => { confirming.current = false; } },
          { text: action === 'disconnect' ? 'Disconnect' : incoming ? 'Decline' : 'End call', style: 'destructive', onPress: end }],
        { cancelable: true, onDismiss: () => { confirming.current = false; } });
    } else if (action === 'users') setupController.deselect();
    else if (action === 'cancel-connect') void vm.run('Cancel connection', callController.disconnect);
    else if (action === 'credentials') navigation.navigate('credentials');
    else if (Platform.OS === 'android') BackHandler.exitApp();
  }, [route.name, vm.ongoing, vm.connection.state, vm.provider, vm.call, vm.state, vm.run, vm.inspection.preparingCall, navigation]);
  const connecting = vm.connection.state === 'CONNECTING' || vm.connection.state === 'RECONNECTING';
  const protectsSession = focused && ((route.name === 'call' && vm.ongoing) ||
    (route.name === 'lobby' && (vm.connection.state === 'CONNECTED' || connecting)) ||
    ((route.name === 'connecting' || route.name === 'credentials') && connecting));
  usePreventRemove(protectsSession, ({ data }) => {
    // SDK state changes reset the stack. Only a user back action needs confirmation.
    if (data.action.type === 'RESET') navigation.dispatch(data.action);
    else requestBack();
  });
  useEffect(() => navigation.addListener('beforeRemove', (event) => {
    if (route.name === 'credentials' && !protectsSession && ['GO_BACK', 'POP'].includes(event.data.action.type)) setupController.deselect();
  }), [navigation, route.name, protectsSession]);
  const body = route.name === 'users' ? <UsersScreen /> : route.name === 'credentials' ? <CredentialsScreen />
    : route.name === 'connecting' ? <ConnectingScreen /> : <LobbyScreen />;
  const scroll = <ScrollView style={{ flex: 1 }} contentContainerStyle={{ flexGrow: 1 }} keyboardShouldPersistTaps="handled" keyboardDismissMode="on-drag">{body}</ScrollView>;
  return <View style={{ flex: 1, backgroundColor: route.name === 'call' ? colors.navy : colors.paper,
    paddingBottom: vm.keyboardVisible ? 0 : INSPECTOR_PEEK + insets.bottom }}>
    {route.name === 'call' && vm.state.systemIncomingCallVisible ? scroll : route.name === 'call' ? <ActiveCallScreen onBack={requestBack} /> : landscape ? <>
      <View style={{ height: insets.top, backgroundColor: colors.navy }} />
      <View style={{ flex: 1, flexDirection: 'row', paddingLeft: insets.left, paddingRight: insets.right }}>
        <ScrollView style={{ width: '43%', flexGrow: 0, flexShrink: 0, backgroundColor: colors.navy }}><CallingHeader route={route.name} onBack={requestBack} compact /></ScrollView>{scroll}
      </View></> : <><CallingHeader route={route.name} onBack={requestBack} collapsed={vm.keyboardVisible} />{scroll}</>}
    {!vm.keyboardVisible ? <Text numberOfLines={1} style={{ fontSize: 11, color: route.name === 'call' ? colors.onNavyMuted : colors.muted, paddingHorizontal: 18, paddingVertical: 8 }}>
      {vm.inspection.message || `Calling SDK ${LokalCalling.sdkVersion()} · ${vm.connection.state.toLowerCase()}`}</Text> : null}
  </View>;
}

export function CallingNavigator() {
  const vm = useDemo();
  const [ready, setReady] = useState(false);
  const [current, setCurrent] = useState<DemoRoute>('users');
  const [availableHeight, setAvailableHeight] = useState(0);
  useEffect(() => {
    if (!ready || !navigationRef.isReady()) return;
    const target = sessionRoute(current, vm.showCallScreen, vm.connection.state, vm.preparation.selected);
    if (target === current) return;
    const existing = navigationRef.getRootState()?.routes ?? [];
    const routes = chains[target].map((name) => ({ name, key: existing.find((route) => route.name === name)?.key }));
    navigationRef.resetRoot({ index: routes.length - 1, routes });
  }, [ready, current, vm.showCallScreen, vm.connection.state, vm.preparation.selected]);
  return <KeyboardAvoidingView style={{ flex: 1, backgroundColor: colors.paper }} behavior={Platform.OS === 'ios' ? 'padding' : undefined}>
    <View style={{ flex: 1 }} onLayout={({ nativeEvent }) => setAvailableHeight(nativeEvent.layout.height)}>
    <NavigationContainer ref={navigationRef} onReady={() => setReady(true)} onStateChange={() => setCurrent(navigationRef.getCurrentRoute()?.name as DemoRoute ?? 'users')}>
      <Stack.Navigator initialRouteName="users" screenOptions={{ headerShown: false, animation: 'slide_from_right', gestureEnabled: true,
        contentStyle: { backgroundColor: colors.paper } }}>
        {(['users', 'credentials', 'connecting', 'lobby', 'call'] as const).map((name) => <Stack.Screen key={name} name={name} component={DemoScene} />)}
      </Stack.Navigator>
    </NavigationContainer>
    <InspectorSheet availableHeight={availableHeight} />
    </View>
  </KeyboardAvoidingView>;
}
