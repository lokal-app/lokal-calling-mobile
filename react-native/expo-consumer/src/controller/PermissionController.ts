import { LokalCalling, type CallingOptions } from '@lokal-dev/react-native-calling';
import { LokalCore, type Permission, type PermissionState, type PermissionStep } from '@lokal-dev/react-native-core';
import { Platform } from 'react-native';
import type { DemoTimeline } from '../timeline/DemoTimeline';

type Permissions = { microphone: PermissionState; notifications: PermissionState; fullScreen: PermissionState; backgroundRing: boolean;
  foregroundRingingEnabled: boolean; endCallWhenAppClosed: boolean; showHangUpInNotification: boolean; startOnSpeaker: boolean; ringtone: string | null; blocked: boolean };

/** Core's permissions (LokalCore), and Calling's settings. Permission states are read asynchronously, so they start as DENIED. */
export class PermissionController {
  private readonly listeners = new Set<() => void>();
  private readonly timeline: DemoTimeline;
  private state: Permissions = { microphone: 'DENIED', notifications: 'DENIED', fullScreen: 'DENIED',
    backgroundRing: LokalCalling.canRingInBackground, ...LokalCalling.options, blocked: false };

  constructor(timeline: DemoTimeline) { this.timeline = timeline; }
  getSnapshot = (): Permissions => this.state;
  subscribe = (listener: () => void): (() => void) => { this.listeners.add(listener); return () => this.listeners.delete(listener); };
  private update(change: Partial<Permissions>): void { this.state = { ...this.state, ...change }; this.listeners.forEach((listener) => listener()); }
  refresh = async (): Promise<void> => {
    const [microphone, notifications, fullScreen] = await Promise.all(
      (['MICROPHONE', 'NOTIFICATIONS', 'FULL_SCREEN'] as const).map((permission) => LokalCore.permissionState(permission)));
    this.update({ microphone, notifications, fullScreen, backgroundRing: LokalCalling.canRingInBackground,
      blocked: this.state.blocked && microphone === 'DENIED' });
  };
  /**
   * Asks Core for [permission], recording the step it offered and the state afterwards. A button tap is the user's yes
   * to that one step. With [dialogOnly], a settings page is left unopened; the step comes back so the caller can offer it.
   */
  private async ask(permission: Permission, dialogOnly = false): Promise<PermissionStep | null> {
    let offered: PermissionStep | null = null;
    const state = await LokalCore.requestPermission(permission, (step) => {
      offered = step;
      const goAhead = !dialogOnly || step.action === 'SHOW_DIALOG';
      this.timeline.record('answer', `LokalCore.requestPermission(${permission}) step`, { ...step, goAhead });
      return goAhead;
    });
    this.timeline.record('answer', `LokalCore.requestPermission(${permission})`, state);
    await this.refresh();
    return offered;
  }
  /** The dialog only: when the settings page is all that's left, the app's own "Turn on the microphone" alert offers it. */
  askMicrophone = async (): Promise<void> => {
    const offered = await this.ask('MICROPHONE', true);
    if (offered?.action === 'OPEN_SETTINGS') this.update({ blocked: true });
  };
  askTwice = async (): Promise<void> => { await Promise.all([this.askMicrophone(), this.askMicrophone()]); };
  askNotifications = async (): Promise<void> => { await this.ask('NOTIFICATIONS'); };
  /** Full screen has no dialog: each tap opens one setting that's off (Android 14's, then Xiaomi's or vivo's switch). */
  askFullScreen = async (): Promise<void> => { await this.ask('FULL_SCREEN'); };
  /** The microphone's next step, which is its settings page once blocked. */
  openMicrophoneSettings = async (): Promise<void> => { await this.ask('MICROPHONE'); };
  /** Changes the SDK's options, and shows what the SDK saved. */
  private configure(changes: Partial<CallingOptions>): void {
    LokalCalling.configure(changes);
    this.update(LokalCalling.options);
    this.timeline.record('command', 'configure', changes);
  }
  setSpeaker = (startOnSpeaker: boolean): void => this.configure({ startOnSpeaker });
  setForegroundRinging = (foregroundRingingEnabled: boolean): void => this.configure({ foregroundRingingEnabled });
  setEndCallWhenAppClosed = (endCallWhenAppClosed: boolean): void => this.configure({ endCallWhenAppClosed });
  setHangUpInNotification = (showHangUpInNotification: boolean): void => this.configure({ showHangUpInNotification });
  setTestRingtone = (enabled: boolean): void =>
    this.configure({ ringtone: enabled ? Platform.OS === 'ios' ? 'test_ring.caf' : 'content://settings/system/notification_sound' : null });
  showBlocked = (): void => this.update({ blocked: true, microphone: 'DENIED' });
  dismissBlocked = (): void => this.update({ blocked: false });
}
