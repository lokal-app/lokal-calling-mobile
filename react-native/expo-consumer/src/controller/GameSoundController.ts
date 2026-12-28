import type { DemoTimeline } from '../timeline/DemoTimeline';

/** The native player (modules/game-sound). `start` answers why it couldn't play, or null. */
export type GameSoundPlayer = {
  start(): Promise<string | null>;
  stop(): Promise<void>;
  /** A report while it plays, such as a restart after the phone's audio changed. */
  addListener(event: 'onReport', listener: (report: { message: string; good: boolean }) => void): { remove(): void };
};

/**
 * A game's own sound, to test how a call meets it: a short melody in a loop, as a game plays its music. The State
 * tab turns it on and off. The timeline gets each change, and why it stopped if it couldn't play.
 */
export class GameSoundController {
  private playing = false;
  private readonly listeners = new Set<() => void>();
  private readonly timeline: DemoTimeline;
  private readonly player: () => GameSoundPlayer;
  private reports: { remove(): void } | null = null;
  /** Counts each turn of the switch, so a start that answers late knows it was replaced. */
  private turn = 0;

  /** `player` is read on first use, so a build without the native module still starts. */
  constructor(timeline: DemoTimeline, player: () => GameSoundPlayer) { this.timeline = timeline; this.player = player; }
  getSnapshot = (): boolean => this.playing;
  subscribe = (listener: () => void): (() => void) => { this.listeners.add(listener); return () => this.listeners.delete(listener); };
  private update(playing: boolean): void { this.playing = playing; this.listeners.forEach((listener) => listener()); }

  set = async (on: boolean): Promise<void> => {
    if (on === this.playing) return;
    const turn = ++this.turn;
    this.update(on);
    this.timeline.record('command', `game sound = ${on}`, on, undefined, { summary: String(on), tone: 'good' });
    if (!on) { await this.silence(); return; }
    try {
      const player = this.player();
      this.reports ??= player.addListener('onReport', (report) => this.report(report.message, report.good));
      const failure = await player.start();
      if (failure !== null) this.failed(failure, turn);
    } catch (error) { this.failed(`Can't play: ${error instanceof Error ? error.message : String(error)}`, turn); }
  };

  /** A start failed. Only the latest turn's failure turns the switch off: a later start may be playing. */
  private failed(message: string, turn: number): void {
    if (turn === this.turn) { this.report(message, false); return; }
    this.timeline.record('answer', 'game sound', message, undefined, { summary: `${message} (an earlier start)`, tone: 'bad' });
  }

  /** It couldn't start, or couldn't start again: the switch goes back to off. */
  private report(message: string, good: boolean): void {
    this.timeline.record('answer', 'game sound', message, undefined, { summary: message, tone: good ? 'good' : 'bad' });
    if (good || !this.playing) return;
    this.update(false);
    void this.silence();
  }

  private async silence(): Promise<void> {
    try { await this.player().stop(); }
    catch (error) { this.timeline.record('error', 'game sound', String(error)); }
  }
}
