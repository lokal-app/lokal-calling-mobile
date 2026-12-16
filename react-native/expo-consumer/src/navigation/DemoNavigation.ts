import type { ConnectionState } from '@lokal-dev/react-native-calling';

export type DemoRoute = 'users' | 'credentials' | 'connecting' | 'lobby' | 'call';
export type DemoRoutes = { [Route in DemoRoute]: undefined };
export type BackAction = 'exit' | 'users' | 'credentials' | 'cancel-connect' | 'disconnect' | 'end-call';

export function sessionRoute(current: DemoRoute, ongoing: boolean, connection: ConnectionState, selected: boolean): DemoRoute {
  if (ongoing) return 'call';
  if (connection === 'CONNECTED') return 'lobby';
  if (connection === 'RECONNECTING' && (current === 'lobby' || current === 'call')) return 'lobby';
  if (connection === 'CONNECTING' || connection === 'RECONNECTING') return 'connecting';
  if (!selected) return 'users';
  return ['call', 'lobby', 'connecting', 'users'].includes(current) ? 'credentials' : current;
}

export function backRequest(route: DemoRoute, ongoing: boolean, connection: ConnectionState): BackAction {
  if (ongoing) return 'end-call';
  if (connection === 'CONNECTING' || connection === 'RECONNECTING') return 'cancel-connect';
  if (connection === 'CONNECTED') return 'disconnect';
  if (route === 'credentials') return 'users';
  return route === 'users' ? 'exit' : 'credentials';
}

export function showAppCallScreen(phase: string, systemIncomingCallVisible: boolean): boolean {
  return phase !== 'INCOMING' || !systemIncomingCallVisible;
}
