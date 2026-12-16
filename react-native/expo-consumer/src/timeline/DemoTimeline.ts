export type TimelineKind = 'command' | 'event' | 'backend' | 'answer' | 'log' | 'error' | 'token' | 'state';
export type TimelineTone = 'good' | 'info' | 'warn' | 'bad' | 'neutral';
export const TIMELINE_LIMIT = 500;
export const timelineFilters = ['All', 'Events', 'Commands', 'Logs', 'Tokens', 'Backend', 'State', 'This call', 'Errors'] as const;
export type TimelineFilter = typeof timelineFilters[number];
export type TimelineEntry = {
  id: number;
  at: number;
  kind: TimelineKind;
  title: string;
  data?: unknown;
  callId?: string;
  summary: string;
  tone: TimelineTone;
};

export function utcTime(at: number): string { return new Date(at).toISOString().slice(11, 23); }
export function rawText(value: unknown): string {
  if (typeof value === 'string') return value;
  return JSON.stringify(value, null, 2) ?? '';
}
export function keepsEntry(filter: TimelineFilter, entry: TimelineEntry, callId?: string): boolean {
  if (filter === 'All') return true;
  if (filter === 'This call') return callId !== undefined && entry.callId === callId;
  if (filter === 'Errors') return entry.tone === 'bad';
  const kinds = { Events: 'event', Commands: 'command', Logs: 'log', Tokens: 'token', Backend: 'backend', State: 'state' };
  return entry.kind === kinds[filter] || (filter === 'Commands' && entry.kind === 'answer');
}
export function timelineText(entries: readonly TimelineEntry[]): string {
  return entries.map((entry) => `${utcTime(entry.at)} UTC ${entry.kind} ${entry.title}: ${entry.summary}` +
    (entry.callId ? ` [call ${entry.callId}]` : '') + (entry.data === undefined ? '' : `\n${rawText(entry.data)}`)).join('\n\n');
}

export class DemoTimeline {
  private entries: readonly TimelineEntry[] = [];
  private nextId = 1;
  private readonly listeners = new Set<() => void>();

  getSnapshot = (): readonly TimelineEntry[] => this.entries;
  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  record(kind: TimelineKind, title: string, data?: unknown, callId?: string,
    detail: { summary?: string; tone?: TimelineTone } = {}): void {
    // Preserve what was observed then, even if a returned handle changes later.
    const snapshot = data === undefined ? undefined : JSON.parse(JSON.stringify(data));
    const summary = detail.summary ?? (data === undefined ? title : typeof data === 'string' ? data : JSON.stringify(data) ?? title);
    const tone = detail.tone ?? (kind === 'error' ? 'bad' : kind === 'event' ? 'info' : kind === 'token' ? 'warn' : 'neutral');
    this.entries = [...this.entries.slice(-(TIMELINE_LIMIT - 1)), { id: this.nextId++, at: Date.now(), kind, title, data: snapshot, callId, summary, tone }];
    this.listeners.forEach((listener) => listener());
  }

  clear(): void { this.entries = []; this.listeners.forEach((listener) => listener()); }
}
