import type { CallState, ProviderConnection } from '@lokal-dev/react-native-calling';

/**
 * The line above the Inspector, as in the Compose demo. An error is drawn in red on one line, and a tap opens the
 * whole of it: a provider's message can run to many lines.
 */
export type DemoStatus = { text: string; isError: boolean };

/** The status line for the current call, or for the connection when there's no call. [provider] is the provider's name. */
export function displayMessage(state: CallState, connection: ProviderConnection, provider: string): string {
  const status = state.status;
  if (status.type === 'failed') return status.error.message;
  if (status.type === 'ongoing') return status.phase === 'PREPARING' ? 'Preparing call…' : "Audio calls use this device's setup.";
  if (status.type === 'ended') {
    switch (status.reason) {
      case 'NO_ANSWER': return 'No answer.';
      case 'DECLINED': return 'Call declined.';
      case 'BUSY': return 'Partner is busy.';
      case 'UNREACHABLE': return "Partner can't be reached right now.";
      case 'ANSWERED_ELSEWHERE': return 'Someone else answered.';
      case 'REFUSED': return 'The backend refused the call.';
      case 'ENDED_BY_SERVER': return 'The backend ended the call.';
      default: return 'Call ended.';
    }
  }
  if (connection.error) return connection.error.message;
  if (connection.state === 'RECONNECTING') return `Reconnecting to ${provider}… A call made now waits for it.`;
  if (connection.state === 'CONNECTING') return `Connecting to ${provider}…`;
  return connection.state === 'CONNECTED' ? 'Ready to call your test partner.' : 'Connect both devices to start.';
}

/**
 * A failed call is an error. So is a failed connection, when there's no call. A call that ended says how it ended, as
 * in the Compose demo: the header's chip still shows the connection's error.
 */
export function displayStatus(state: CallState, connection: ProviderConnection, provider: string): DemoStatus {
  return { text: displayMessage(state, connection, provider), isError: state.status.type === 'failed' || (state.status.type === 'idle' && connection.error !== null) };
}

/**
 * What to show when [what] threw [error]: the error's own message. The stack trace goes to the timeline.
 */
export function failureText(what: string, error: unknown): string {
  const message = error instanceof Error ? error.message : String(error ?? '');
  return message.trim() ? `${what} failed: ${message}` : `${what} failed with no message. The log has the details.`;
}
