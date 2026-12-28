import type { CallSummaryJson } from '@lokal-dev/react-native-calling';

/** The last finished call's summary, for the bar above the Inspector. Gone once closed, and replaced by the next call's. */
export class SummaryStore {
  private summary: CallSummaryJson | null = null;
  private readonly listeners = new Set<() => void>();

  getSnapshot = (): CallSummaryJson | null => this.summary;
  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };
  /** The calls seen since the last connect or disconnect, and the ones seen before it. */
  private readonly seen = new Set<string>();
  private readonly earlier = new Set<string>();

  /** The app saw this call: it became the current call, or sent an event. */
  saw = (callId: string): void => { this.seen.add(callId); };
  /** A finished call's summary. One whose call was seen before the last connect or disconnect stays off the bar. */
  show = (summary: CallSummaryJson): void => { if (!this.earlier.has(summary.call_id)) this.set(summary); };
  /**
   * A connect or a disconnect: the bar is cleared. A call it ended sends its summary after it, at no set moment,
   * so that summary is told by its call ID. Not by time: the phone's clock can be changed during a call.
   */
  newSession = (): void => {
    this.seen.forEach((callId) => this.earlier.add(callId));
    this.seen.clear();
    this.set(null);
  };
  close = (): void => this.set(null);
  private set(summary: CallSummaryJson | null): void {
    this.summary = summary;
    this.listeners.forEach((listener) => listener());
  }
}
