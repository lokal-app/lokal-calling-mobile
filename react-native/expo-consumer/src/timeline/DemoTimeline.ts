export type TimelineKind = 'command' | 'event' | 'backend' | 'answer' | 'log' | 'error' | 'token' | 'state';
export type TimelineTone = 'good' | 'info' | 'warn' | 'bad' | 'neutral';
export const TIMELINE_LIMIT = 1000;
/** How many of the provider's own lines are kept. One connected Stream call logs about a thousand. */
export const VENDOR_LIMIT = 3000;
export const timelineFilters = ['All', 'Events', 'Commands', 'Logs', 'Tokens', 'Backend', 'State', 'This call', 'Errors', 'Non-fatals'] as const;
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
  /** A line of the provider's own library, such as Stream's, not of the SDK. */
  vendor?: boolean;
};

const VENDOR_TAG = 'Stream';
/** The Stream provider tags every line of Stream's own log "Stream" or "Stream/...". */
export function isVendorTag(tag: string | null | undefined): boolean { return tag === VENDOR_TAG || tag?.startsWith(`${VENDOR_TAG}/`) === true; }
/** A log line with its tag first, as `<tag>`, which tells Stream's own lines from the SDK's. */
export function taggedMessage(tag: string | null | undefined, message: string): string { return tag == null ? message : `<${tag}> ${message}`; }
/** Both lists in the order they were recorded. */
export function mergedEntries(entries: readonly TimelineEntry[], vendor: readonly TimelineEntry[]): readonly TimelineEntry[] {
  return [...entries, ...vendor].sort((a, b) => a.id - b.id);
}

/** A log entry's title for the logger's level, as the Compose demo words it. */
export function logTitle(level: 'd' | 'i' | 'w' | 'e' | 'nonFatal'): string {
  return { d: 'debug', i: 'info', w: 'warning', e: 'error', nonFatal: 'non_fatal' }[level];
}

/** A non-fatal's title starts with this. Its event's name follows. */
const NON_FATAL_TITLE = 'non_fatal';
/** A non-fatal's title, with its event's name when it has one. */
export function nonFatalTitle(event?: string): string { return event ? `${NON_FATAL_TITLE} · ${event}` : NON_FATAL_TITLE; }
/** Something the SDK asks the app to report to its error service. The Inspector makes these stand out. */
export function isNonFatal(entry: TimelineEntry): boolean { return entry.kind === 'log' && entry.title.startsWith(NON_FATAL_TITLE); }
export function nonFatalsLabel(count: number): string { return count === 1 ? '1 non-fatal' : `${count} non-fatals`; }

/** The kind in the timeline's own short word. */
export function kindLabel(kind: TimelineKind): string { return kind === 'command' ? 'cmd' : kind; }
export function utcTime(at: number): string { return new Date(at).toISOString().slice(11, 23); }
export function rawText(value: unknown): string {
  if (typeof value === 'string') return value;
  return JSON.stringify(value, null, 2) ?? '';
}
export function keepsEntry(filter: TimelineFilter, entry: TimelineEntry, callId?: string): boolean {
  if (filter === 'All') return true;
  if (filter === 'This call') return callId !== undefined && entry.callId === callId;
  if (filter === 'Errors') return entry.tone === 'bad';
  if (filter === 'Non-fatals') return isNonFatal(entry);
  const kinds = { Events: 'event', Commands: 'command', Logs: 'log', Tokens: 'token', Backend: 'backend', State: 'state' };
  return entry.kind === kinds[filter] || (filter === 'Commands' && entry.kind === 'answer');
}
export function timelineText(entries: readonly TimelineEntry[]): string {
  return entries.map((entry) => `${utcTime(entry.at)} UTC ${entry.kind} ${entry.title}: ${entry.summary}` +
    (entry.callId ? ` [call ${entry.callId}]` : '') + (entry.data === undefined ? '' : `\n${rawText(entry.data)}`)).join('\n\n');
}

export class DemoTimeline {
  private entries: readonly TimelineEntry[] = [];
  /** The provider's own lines, kept apart so they don't push the SDK's out. The Inspector shows them on request. */
  private vendorEntries: readonly TimelineEntry[] = [];
  /** One count for both lists, so their entries sort into one order. */
  private nextId = 1;
  private readonly listeners = new Set<() => void>();

  getSnapshot = (): readonly TimelineEntry[] => this.entries;
  getVendorSnapshot = (): readonly TimelineEntry[] => this.vendorEntries;
  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  record(kind: TimelineKind, title: string, data?: unknown, callId?: string,
    detail: { summary?: string; tone?: TimelineTone; vendor?: boolean } = {}): void {
    // Preserve what was observed then, even if a returned handle changes later.
    const snapshot = data === undefined ? undefined : JSON.parse(JSON.stringify(data));
    const summary = detail.summary ?? (data === undefined ? title : typeof data === 'string' ? data : JSON.stringify(data) ?? title);
    const tone = detail.tone ?? (kind === 'error' ? 'bad' : kind === 'event' ? 'info' : kind === 'token' ? 'warn' : 'neutral');
    const entry: TimelineEntry = { id: this.nextId++, at: Date.now(), kind, title, data: snapshot, callId, summary, tone, ...(detail.vendor ? { vendor: true } : {}) };
    if (detail.vendor) this.vendorEntries = [...this.vendorEntries.slice(-(VENDOR_LIMIT - 1)), entry];
    else this.entries = [...this.entries.slice(-(TIMELINE_LIMIT - 1)), entry];
    this.listeners.forEach((listener) => listener());
  }

  clear(): void { this.entries = []; this.vendorEntries = []; this.listeners.forEach((listener) => listener()); }
}
