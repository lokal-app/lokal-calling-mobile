import type { CallSummaryJson, CallSummaryUpload } from '@lokal-dev/react-native-calling';

import type { UploadReply } from '../data/DemoSettings.ts';

/** One time the SDK gave the uploader a summary, and what the demo's backend answered. */
export type UploadTry = { callId: string; userId: string | null; reply: UploadReply; samples: string };

/** What a summary carried: its samples, or that they were left out. */
export function samplesText(summary: CallSummaryJson): string {
  const timeline = summary.timeline;
  if (!timeline) return 'samples unknown';
  if (!timeline.samples_included) return 'samples left out';
  return `${timeline.samples.length} ${timeline.samples.length === 1 ? 'sample' : 'samples'}`;
}

/** The demo backend's answer to an upload, as the test switch says. */
export function answerUpload(reply: UploadReply): CallSummaryUpload {
  if (reply === 'throw') throw new Error('The backend failed to take the call summary (test switch).');
  return reply;
}

/** The latest upload tries, newest first, for the Inspector. */
export class UploadTries {
  private tries: readonly UploadTry[] = [];
  private readonly listeners = new Set<() => void>();

  getSnapshot = (): readonly UploadTry[] => this.tries;
  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };
  add(summary: CallSummaryJson, reply: UploadReply): UploadTry {
    const made = { callId: summary.call_id, userId: summary.user_id, reply, samples: samplesText(summary) };
    this.tries = [made, ...this.tries].slice(0, 8);
    this.listeners.forEach((listener) => listener());
    return made;
  }
}
