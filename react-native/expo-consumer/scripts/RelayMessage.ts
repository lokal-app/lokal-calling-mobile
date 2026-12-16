import { isObject } from '../src/sdk/TestDocuments.ts';
import { PUSH_LOG_PREFIX, type SimulatedPush } from '../src/push/DemoPushSimulation.ts';

export function readRelayMessage(line: string): SimulatedPush | null {
  const start = line.indexOf(PUSH_LOG_PREFIX);
  if (start < 0) return null;
  try {
    const value: unknown = JSON.parse(line.slice(start + PUSH_LOG_PREFIX.length, line.lastIndexOf('}') + 1));
    return isObject(value) && typeof value.to === 'string' && isObject(value.push) &&
      typeof value.push.call_id === 'string' && (value.push.action === 'ring' || value.push.action === 'cancel')
      ? { to: value.to, push: value.push } : null;
  } catch { return null; }
}
