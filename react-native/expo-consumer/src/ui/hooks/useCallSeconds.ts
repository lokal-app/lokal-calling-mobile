import { useEffect, useState } from 'react';
import type { CallState } from '@lokal-dev/react-native-calling';

/** Whole seconds since the call connected, ticking each second while it goes on. The SDK's state doesn't tick. */
export function useCallSeconds(state: CallState): number {
  const connectedAt = state.connectedAtMillis;
  const running = connectedAt !== null && state.status.type === 'ongoing';
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    if (!running) return;
    setNow(Date.now());
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, [running, connectedAt]);
  return connectedAt === null ? 0 : Math.max(0, Math.floor((now - connectedAt) / 1000));
}
