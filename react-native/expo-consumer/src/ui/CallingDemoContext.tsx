import { createContext, useContext, useEffect, useSyncExternalStore, type PropsWithChildren } from 'react';
import { Alert, AppState } from 'react-native';
import { useCaller, useCallState, useConnections, useCurrentCall, useOpenedForCall, type CallState, type ProviderConnection } from '@lokal-dev/react-native-calling';
import { callController, demoSession, gameSound, inspector, permissions, setupController, timeline } from '../sdk/CallingSetup';
import { showAppCallScreen } from '../navigation/DemoNavigation';
import { providerFor } from '../providers/DemoProvider';
import { pickedModes } from '../data/DemoSettings';
import { useKeyboardVisible } from './hooks/useKeyboardVisible';

export const emptyCallState: CallState = { status: { type: 'idle' }, microphoneMuted: false, audioRoute: 'EARPIECE', audioDevices: [],
  connectedAtMillis: null, peer: 'NONE', onHold: false, systemIncomingCallVisible: false };
const offline: ProviderConnection = { state: 'DISCONNECTED', error: null };

function useDemoState() {
  const keyboardVisible = useKeyboardVisible();
  const setup = useSyncExternalStore(demoSession.subscribe, demoSession.getSnapshot);
  const preparation = useSyncExternalStore(setupController.subscribe, setupController.getSnapshot);
  const inspection = useSyncExternalStore(inspector.subscribe, inspector.getSnapshot);
  const permission = useSyncExternalStore(permissions.subscribe, permissions.getSnapshot);
  const entries = useSyncExternalStore(timeline.subscribe, timeline.getSnapshot);
  const gameSoundPlaying = useSyncExternalStore(gameSound.subscribe, gameSound.getSnapshot);
  const connections = useConnections();
  const call = useCurrentCall();
  const actualState = useCallState(call) ?? emptyCallState;
  const caller = useCaller(call);
  const state = inspection.preparingCall && actualState.status.type !== 'ongoing'
    ? { ...emptyCallState, status: { type: 'ongoing' as const, phase: 'PREPARING' as const } } : actualState;
  // The provider the demo is set to. Its connection is the one the screens show.
  const provider = providerFor(setup.backendMode);
  // Each picked provider's login, in the order picked, for the lobby's call buttons.
  const providers = pickedModes(setup).map((mode) => { const each = providerFor(mode); return { mode, name: each.name, code: each.code, connection: connections[each.code] ?? offline }; });
  // The session's connection, which the screens follow: the provider on screen's, or another picked one's while
  // that one is offline. So a phone signed in to one provider of two still reaches the lobby.
  const own = connections[provider.code] ?? offline;
  const others = providers.map((row) => row.connection);
  const waiting = (each: ProviderConnection) => each.state === 'CONNECTING' || each.state === 'RECONNECTING';
  const connected = own.state === 'CONNECTED' ? own : others.find((each) => each.state === 'CONNECTED') ?? (waiting(own) ? own : others.find(waiting) ?? own);
  const connection = inspection.connecting && ['DISCONNECTED', 'CLOSED'].includes(connected.state) ? { state: 'CONNECTING' as const, error: null } : connected;
  useOpenedForCall((opened) => timeline.record('event', 'Opened for call', opened.context, opened.callId));
  useEffect(() => {
    const refresh = () => { permissions.refresh().catch((error) => timeline.record('error', 'Permission states', String(error))); };
    refresh();
    const listener = AppState.addEventListener('change', (value) => { if (value === 'active') refresh(); });
    // Calls ring in the background only with notifications on. Core shows no prompt where it can't (iOS after a refusal, Android before 13).
    permissions.askNotifications().catch((error) => timeline.record('error', 'Notification permission', String(error)));
    return () => listener.remove();
  }, []);
  useEffect(() => {
    if (!permission.blocked) return;
    Alert.alert('Turn on the microphone', "Calls need the microphone, and it's turned off for this app. Turn it on? If the system won't ask, this opens Settings.", [
      { text: 'Not now', style: 'cancel', onPress: permissions.dismissBlocked },
      { text: 'Turn on', onPress: () => { permissions.dismissBlocked(); void callController.run('LokalCore.requestPermission(MICROPHONE)', permissions.openMicrophoneSettings); } },
    ], { cancelable: true, onDismiss: permissions.dismissBlocked });
  }, [permission.blocked]);
  return { setup, provider, providers, preparation, inspection, permission, gameSoundPlaying, entries, connections, connection, call, actualState, state, caller, keyboardVisible,
    showCallScreen: state.status.type === 'ongoing' && showAppCallScreen(state.status.phase, state.systemIncomingCallVisible),
    ongoing: state.status.type === 'ongoing', run: callController.run };
}

type CallingDemo = ReturnType<typeof useDemoState>;
const Context = createContext<CallingDemo | null>(null);
export function CallingDemoProvider({ children }: PropsWithChildren) { return <Context.Provider value={useDemoState()}>{children}</Context.Provider>; }
export function useDemo(): CallingDemo {
  const value = useContext(Context);
  if (!value) throw new Error('CallingDemoProvider is missing.');
  return value;
}
