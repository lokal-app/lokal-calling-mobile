import { useEffect, useRef, useState } from 'react';
import { LokalCalling, type CallState } from '@lokal-dev/react-native-calling';
import { EMPTY_LOG, LiveCallLog, type LiveLog } from '../../presentation/LiveCallLog';
import { LiveStatsHistory, type LivePoint } from '../../presentation/LiveStats';

const EVERY_MILLIS = 2_000;

/**
 * The call in progress for the live stats: a point every two seconds for the graphs, and a log of its state changes.
 * [callId] names the call, so a new call starts both afresh. Null is no call.
 */
export function useLiveStats(callId: string | null, state: CallState): { points: LivePoint[]; log: LiveLog } {
  const history = useRef(new LiveStatsHistory()).current;
  const callLog = useRef(new LiveCallLog()).current;
  const [points, setPoints] = useState<LivePoint[]>([]);
  const [log, setLog] = useState<LiveLog>(EMPTY_LOG);
  const latest = useRef(state);
  latest.current = state;
  const phase = state.status.type === 'ongoing' ? state.status.phase : null;

  useEffect(() => {
    setPoints(history.add(null, 0));
    setLog(callLog.reset());
    if (callId === null) return;
    const read = () => {
      const now = latest.current;
      const nowPhase = now.status.type === 'ongoing' ? now.status.phase : null;
      setPoints(history.add(LokalCalling.liveCallQuality(), performance.now(),
        { muted: now.microphoneMuted, held: now.onHold, reconnecting: nowPhase === 'RECONNECTING' || now.peer === 'RECONNECTING' }));
      // The log's times move on too: a reconnect still going on counts up between state changes.
      if (nowPhase !== null) setLog(callLog.add({ phase: nowPhase, peer: now.peer, muted: now.microphoneMuted, held: now.onHold, route: now.audioRoute }, performance.now()));
    };
    read();
    const timer = setInterval(read, EVERY_MILLIS);
    return () => clearInterval(timer);
  }, [callId, history, callLog]);

  useEffect(() => {
    if (callId === null || phase === null) return;
    setLog(callLog.add({ phase, peer: state.peer, muted: state.microphoneMuted, held: state.onHold, route: state.audioRoute }, performance.now()));
  }, [callId, callLog, phase, state.peer, state.microphoneMuted, state.onHold, state.audioRoute]);

  return { points, log };
}
