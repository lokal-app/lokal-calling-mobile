import { millisShort as millisText, rounded } from './LiveStats.ts';
import type { ValueTone } from './SummaryGuide.ts';

// The summary's "From the SDK" card, as in the Compose demo: the summary's JSON in lines, with groups that open.

/** One line of the card. A group opens on a tap to show the lines under it. [path] names the line among all of them. */
export type TreeLine = {
  path: string; depth: number; key: string; value: string | null; group: boolean; open: boolean;
  /** What a group holds, in a few words: "15 fields", "8 events · 2 unusual". */
  hint: string | null;
  tone: ValueTone;
  /** The value is null: nothing was measured, or there is none. */
  absent: boolean;
  /** A line that only closes a JSON group, or says how many lines were left out. It can't be tapped. */
  plain: boolean;
  /** A group that is a list, which the JSON view opens with a square bracket. */
  array: boolean;
};

type Json = unknown;
/** The fields shown first in the Fields view. The rest wait behind one "more fields" line. */
const firstFields = ['call_id', 'provider', 'direction', 'duration_seconds', 'time_to_connect_millis', 'reconnect_count', 'error'];
const unusualTypes = ['HIGH_LOSS', 'HIGH_DELAY', 'POOR_NETWORK', 'NO_AUDIO_ARRIVING', 'SLOW_CONNECT'];
const MORE = 'more';
/** A long call has hundreds of samples. The card shows the first of them, and Copy gives all. */
const MAX_CHILDREN = 60;
const BAD_LOSS = 10;
export const openAtFirst: ReadonlySet<string> = new Set(['quality']);

function isObject(value: Json): value is Record<string, Json> { return value !== null && typeof value === 'object' && !Array.isArray(value); }
function isPrimitive(value: Json): boolean { return value === null || typeof value !== 'object'; }
function line(path: string, depth: number, key: string, more: Partial<TreeLine> = {}): TreeLine {
  return { path, depth, key, value: null, group: false, open: false, hint: null, tone: 'PLAIN', absent: false, plain: false, array: false, ...more };
}
function counted(count: number, what: string): string { return count === 1 ? `1 ${what}` : `${count} ${what}s`; }
/** A fraction cut to two places, to fit the card. Copy and the JSON view keep every digit. */
function short(value: Json): string { return typeof value === 'number' && !Number.isInteger(value) ? String(Math.round(value * 100) / 100) : String(value); }
function absentText(path: string): string { return path.startsWith('quality/') || path.includes('/samples/') ? 'not measured' : 'none'; }
function isMeasure(value: Record<string, Json>): boolean { const keys = Object.keys(value); return keys.length === 3 && ['average', 'worst', 'latest'].every((key) => keys.includes(key)); }
function number(value: Json, key: string): number | null { const one = isObject(value) ? value[key] : null; return typeof one === 'number' ? one : null; }
function measureText(value: Record<string, Json>): string {
  return (['average', 'worst', 'latest'] as const).map((key) => { const one = number(value, key); return one === null ? null : `${key === 'average' ? 'avg' : key} ${rounded(one)}`; })
    .filter(Boolean).join(' · ');
}
function text(value: Json, key: string): string | null { const one = isObject(value) ? value[key] : null; return one === null || one === undefined || typeof one === 'object' ? null : String(one); }
function isUnusual(value: Json): boolean { return unusualTypes.includes(text(value, 'type') ?? ''); }
function atText(value: Json): string | null { const at = number(value, 'at_millis'); return at === null ? null : millisText(at); }

/** What a group holds, so it says something while closed. */
function hint(path: string, element: Json): string | null {
  if (path === 'timeline' && isObject(element)) {
    const events = Array.isArray(element.events) ? element.events : null;
    const unusual = events?.filter(isUnusual).length ?? 0;
    return [events ? counted(events.length, 'event') : null, unusual > 0 ? `${unusual} unusual` : null,
      Array.isArray(element.samples) ? counted(element.samples.length, 'sample') : null].filter(Boolean).join(' · ');
  }
  if (path === 'provider_stats' && isObject(element)) return counted(Object.keys(element).length, 'key');
  // One event: what and when. One sample: when.
  if (path.startsWith('timeline/events/')) return [text(element, 'type'), atText(element)].filter(Boolean).join(' · ');
  if (path.startsWith('timeline/samples/')) return atText(element);
  if (Array.isArray(element)) return counted(element.length, 'item');
  return isObject(element) ? counted(Object.keys(element).length, 'field') : null;
}

/** The same tones as the cards above: a reconnect is worth a look, an error or a bad loss is trouble. */
function tone(path: string, element: Json): ValueTone {
  const key = path.slice(path.lastIndexOf('/') + 1);
  if (path === 'error' && element !== null) return 'BAD';
  if (path === 'reconnect_count' && typeof element === 'number' && element > 0) return 'FAIR';
  if (key === 'worst_network_quality' && element === 'POOR') return 'BAD';
  if (key.endsWith('_loss_percent') && isObject(element) && (number(element, 'worst') ?? 0) >= BAD_LOSS) return 'BAD';
  if (key === 'worst' && path.includes('_loss_percent/') && typeof element === 'number' && element >= BAD_LOSS) return 'BAD';
  if (path.startsWith('timeline/events/') && isUnusual(element)) return 'BAD';
  if (path === 'timeline' && isObject(element) && Array.isArray(element.events) && element.events.some(isUnusual)) return 'FAIR';
  return 'PLAIN';
}

/**
 * The summary in lines for the card. [fields] is the Fields view: the main fields first, a measure on one line and
 * a null in words. Otherwise it is the JSON view: the keys and values as an app would send them. [open] holds the
 * paths of the open groups.
 */
export function summaryLines(json: Record<string, Json>, fields: boolean, open: ReadonlySet<string>): TreeLine[] {
  const lines: TreeLine[] = [];
  const add = (key: string, element: Json, path: string, depth: number) => {
    const shown = fields ? key : `"${key}"`;
    const lineTone = tone(path, element);
    if (element === null) lines.push(line(path, depth, shown, { value: fields ? absentText(path) : 'null', absent: true }));
    else if (isPrimitive(element)) lines.push(line(path, depth, shown, { value: fields ? short(element) : JSON.stringify(element), tone: lineTone }));
    else if (fields && isObject(element) && isMeasure(element)) lines.push(line(path, depth, shown, { value: measureText(element), tone: lineTone }));
    else {
      const array = Array.isArray(element);
      const children: [string, Json][] = array ? (element as Json[]).map((child, index) => [`[${index}]`, child]) : Object.entries(element as Record<string, Json>);
      const isOpen = open.has(path);
      lines.push(line(path, depth, shown, { group: true, open: isOpen, hint: hint(path, element), tone: lineTone, array,
        value: fields || isOpen ? null : array ? '[ … ]' : '{ … }' }));
      if (!isOpen) return;
      children.slice(0, MAX_CHILDREN).forEach(([childKey, child]) => add(childKey, child, `${path}/${childKey}`, depth + 1));
      if (children.length > MAX_CHILDREN) lines.push(line(`${path}/…`, depth + 1, `${children.length - MAX_CHILDREN} more. Copy gives all.`, { plain: true }));
      if (!fields) lines.push(line(`${path}/end`, depth, array ? ']' : '}', { plain: true }));
    }
  };
  const entries = Object.entries(json);
  if (!fields) { entries.forEach(([key, element]) => add(key, element, key, 0)); return lines; }
  const others = entries.filter(([key]) => !firstFields.includes(key));
  const rest = others.filter(([, element]) => isPrimitive(element));
  const groups = others.filter(([, element]) => !isPrimitive(element));
  firstFields.forEach((key) => { if (key in json) add(key, json[key], key, 0); });
  if (rest.length) {
    const isOpen = open.has(MORE);
    lines.push(line(MORE, 0, `${rest.length} more fields`, { group: true, open: isOpen }));
    if (isOpen) rest.forEach(([key, element]) => add(key, element, key, 1));
  }
  groups.forEach(([key, element]) => add(key, element, key, 0));
  return lines;
}
