import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from 'react';

import {
  type CallHandle,
  type CallQualityJson,
  type CallState,
  type CallSummaryJson,
  type Caller,
  type CallingEvent,
  type CallingProvider,
  type ProviderConnection,
  LokalCalling,
} from './Calling';

// React hooks over the package's listeners, for an app's own call screen. Each one subscribes while the component is
// mounted and unsubscribes after.

/**
 * The latest call (`LokalCalling.currentCall()`), kept up to date. Null before the first call. It stays after the
 * call ends, so a screen can show how it ended: check its state.
 */
export function useCurrentCall(): CallHandle | null {
  const [call, setCall] = useState(LokalCalling.currentCall);
  useEffect(() => {
    const subscription = LokalCalling.addCurrentCallListener(setCall);
    // Read again: the call may have changed between the first read and the subscription.
    setCall(LokalCalling.currentCall());
    return () => subscription.remove();
  }, []);
  return call;
}

/** [call]'s state, live: its phase and clock, mute, audio and hold. Null without a call. */
export function useCallState(call: CallHandle | null): CallState | null {
  const subscribe = useCallback(
    (changed: () => void) => {
      const subscription = call?.addStateListener(changed);
      return () => subscription?.remove();
    },
    [call],
  );
  return useSyncExternalStore(subscribe, () => call?.state() ?? null);
}

/** Who is calling, for an incoming call's screen: its name and photo can change while it rings. Null without a call. */
export function useCaller(call: CallHandle | null): Caller | null {
  const subscribe = useCallback(
    (changed: () => void) => {
      const subscription = call?.addCallerListener(changed);
      return () => subscription?.remove();
    },
    [call],
  );
  return useSyncExternalStore(subscribe, () => call?.caller() ?? null);
}

/** Every registered provider's login status, kept up to date. */
export function useConnections(): Record<CallingProvider, ProviderConnection> {
  const [connections, setConnections] = useState(LokalCalling.connections);
  useEffect(() => {
    const subscription = LokalCalling.addConnectionsListener(setConnections);
    // Read again: the status may have changed between the first read and the subscription.
    setConnections(LokalCalling.connections());
    return () => subscription.remove();
  }, []);
  return connections;
}

/** Calls [listener] with each of the SDK's call events while the component is mounted. Events aren't replayed. */
export function useCallingEvents(listener: (event: CallingEvent) => void): void {
  const latest = useLatest(listener);
  useEffect(() => {
    const subscription = LokalCalling.addEventListener((event) => latest.current(event));
    return () => subscription.remove();
  }, [latest]);
}

/**
 * Android: calls [listener] with the call to show when the SDK's call notification opened the app, also for the one
 * that started it. Use it in a component that stays mounted, such as the app's root. Never on iOS.
 */
export function useOpenedForCall(listener: (call: CallHandle) => void): void {
  const latest = useLatest(listener);
  useEffect(() => {
    const subscription = LokalCalling.addOpenedForCallListener((call) => latest.current(call));
    return () => subscription.remove();
  }, [latest]);
}

/** Calls [listener] with each finished call's summary while the component is mounted. Summaries aren't replayed. */
export function useCallSummaries(listener: (summary: CallSummaryJson) => void): void {
  const latest = useLatest(listener);
  useEffect(() => {
    const subscription = LokalCalling.addCallSummaryListener((summary) => latest.current(summary));
    return () => subscription.remove();
  }, [latest]);
}

/** The numbers so far of the call in progress, kept up to date. Null with no call, or before the first numbers. */
export function useLiveCallQuality(): CallQualityJson | null {
  const [quality, setQuality] = useState(LokalCalling.liveCallQuality);
  useEffect(() => {
    const subscription = LokalCalling.addLiveCallQualityListener(setQuality);
    // Read again: the numbers may have changed between the first read and the subscription.
    setQuality(LokalCalling.liveCallQuality());
    return () => subscription.remove();
  }, []);
  return quality;
}

/** A ref to the latest [value], so a subscription made once calls the component's latest function. */
function useLatest<T>(value: T): { readonly current: T } {
  const ref = useRef(value);
  useEffect(() => {
    ref.current = value;
  });
  return ref;
}

/** The provider's own numbers of the call in progress, kept up to date. Null with no call, or before the first numbers. */
export function useLiveProviderStats(): Record<string, unknown> | null {
  const [stats, setStats] = useState(LokalCalling.liveProviderStats);
  useEffect(() => {
    const subscription = LokalCalling.addLiveProviderStatsListener(setStats);
    // Read again: the numbers may have changed between the first read and the subscription.
    setStats(LokalCalling.liveProviderStats());
    return () => subscription.remove();
  }, []);
  return stats;
}
