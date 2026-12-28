import { checkLifetime, defaultSettings, NO_CREDENTIALS, SAMPLE_LIMITS, STEP_DELAYS, STEP_MODES, STEP_REPLIES, UPLOAD_REPLIES, type BackendMode, type DemoSettings } from '../data/DemoSettings.ts';
import { providerFor } from '../providers/DemoProvider.ts';
import { readPick, toggledPick } from '../providers/PickedProviders.ts';
import { DemoUsers } from '../data/DemoUsers.ts';
import { isObject, TestDocuments } from '../sdk/TestDocuments.ts';

export class DemoSession {
  readonly users: DemoUsers;
  readonly documents = new TestDocuments();
  private state: DemoSettings;
  private connectedSetup: DemoSettings | null = null;
  private readonly listeners = new Set<() => void>();

  constructor(defaultUser: string, saved?: unknown) {
    const value = isObject(saved) ? saved : {};
    this.users = new DemoUsers(value.users);
    const userId = typeof value.userId === 'string' && this.users.has(value.userId) ? value.userId : defaultUser;
    this.state = { ...defaultSettings(userId), userName: this.users.nameOf(userId), partnerId: this.users.partnerOf(userId) };
    if (typeof value.lifetime === 'number' && Number.isInteger(value.lifetime) && value.lifetime >= 60 && value.lifetime <= 86400) {
      this.state.lifetime = value.lifetime;
    }
    if (typeof value.channel === 'string') this.state.channel = value.channel;
    // A mode this build no longer has, such as an earlier strict Agora backend, falls back to Agora.
    this.state.providers = readPick(value.providers, value.backendMode);
    this.state.backendMode = this.state.providers[0] ?? (value.backendMode === 'stream' ? 'stream' : 'agora');
    // The step switches are kept, so a call that wakes a closed app is checked the same way.
    if (typeof value.stepHandler === 'boolean') this.state.stepHandler = value.stepHandler;
    const mode = STEP_MODES.find((it) => it === value.stepMode);
    if (mode) this.state.stepMode = mode;
    const reply = STEP_REPLIES.find((it) => it === value.stepReply);
    if (reply) this.state.stepReply = reply;
    const delay = STEP_DELAYS.find((it) => it === value.stepDelaySeconds);
    if (delay !== undefined) this.state.stepDelaySeconds = delay;
    // Kept too, so a summary that waited through a restart gets the same answer.
    if (typeof value.summaryUploader === 'boolean') this.state.summaryUploader = value.summaryUploader;
    const uploadReply = UPLOAD_REPLIES.find((it) => it === value.uploadReply);
    if (uploadReply) this.state.uploadReply = uploadReply;
    if (SAMPLE_LIMITS.includes(value.uploadSamples as number)) this.state.uploadSamples = value.uploadSamples as number;
    if (value.connected === true) this.connectedSetup = { ...this.state };
  }

  getSnapshot = (): DemoSettings => this.state;
  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  update(change: Partial<DemoSettings>): void {
    if (change.lifetime !== undefined) checkLifetime(change.lifetime);
    if (change.renewalLifetime != null) checkLifetime(change.renewalLifetime);
    // The provider on screen is the first one picked.
    const providers = change.backendMode !== undefined && change.providers === undefined
      ? [change.backendMode, ...this.state.providers.filter((mode) => mode !== change.backendMode)] : change.providers;
    this.state = { ...this.state, ...change, ...(providers ? { providers } : {}) };
    this.changed();
  }

  /**
   * Picks the provider `mode`, or drops it if it was picked. The first one picked is the one on screen. The
   * credentials and test data belong to it, so when it changes they start again. Returns whether it changed.
   */
  toggleProvider(mode: BackendMode): boolean {
    const providers = toggledPick(this.state.providers, mode);
    // The backup switch is only on screen with two providers.
    const change = { providers, ...(providers.length < 2 ? { backup: false } : {}) };
    const first = providers[0];
    if (first === undefined || first === this.state.backendMode) { this.update(change); return false; }
    this.documents.resetAll();
    this.update({ ...change, backendMode: first, manualCredentials: false, ...NO_CREDENTIALS });
    return true;
  }

  selectUser(userId: string): void {
    if (!this.users.has(userId)) throw new Error(`No test user ${userId}.`);
    if (userId === this.state.userId) return;
    this.documents.resetAll();
    this.update({ userId, userName: this.users.nameOf(userId), partnerId: this.users.partnerOf(userId), ...NO_CREDENTIALS, manualCredentials: false });
  }

  /** Adds a test user, or throws why it can't: a picked provider may refuse the ID. */
  addUser(id: string, name: string): void {
    this.users.add(id, name, (userId) => this.state.providers.map((mode) => providerFor(mode).newUserProblem?.(userId)).find(Boolean) ?? null);
    this.changed();
  }
  removeUser(id: string): void {
    if (id === this.state.userId) throw new Error('Select another user before removing this one.');
    // The saved state names the user this phone last connected as, so they stay in the list until another connects.
    if (id === this.connectedSetup?.userId) throw new Error('Connect as another user before removing this one.');
    this.users.remove(id);
    this.update({ partnerId: this.users.partnerOf(this.state.userId) });
  }
  choosePartner(id: string): void {
    this.users.choosePartner(this.state.userId, id);
    this.documents.reset('call');
    this.update({ partnerId: id });
  }
  setLifetime(seconds: number): void {
    // Checked first, so a refused value leaves the token edits alone.
    const lifetime = checkLifetime(seconds);
    this.documents.reset('tokens');
    this.update({ lifetime });
  }
  connected(setup: DemoSettings): void { this.connectedSetup = { ...setup }; this.changed(); }
  connectionSetup(): DemoSettings { return { ...(this.connectedSetup ?? this.state) }; }
  hasConnectedIdentity(): boolean { return this.connectedSetup !== null; }
  saveDocument(document: import('../sdk/TestDocuments').TestDocument, text: string): void { this.documents.save(document, text); this.changed(); }
  resetDocument(document: import('../sdk/TestDocuments').TestDocument): void { this.documents.reset(document); this.changed(); }
  resetDocuments(): void { this.documents.resetAll(); this.changed(); }

  saved(): object {
    const setup = this.connectedSetup ?? this.state;
    const { stepHandler, stepMode, stepReply, stepDelaySeconds, summaryUploader, uploadReply, uploadSamples } = this.state;
    return { users: this.users.saved(), userId: setup.userId, lifetime: setup.lifetime, backendMode: setup.backendMode, providers: setup.providers, channel: setup.channel,
      connected: this.connectedSetup !== null, stepHandler, stepMode, stepReply, stepDelaySeconds, summaryUploader, uploadReply, uploadSamples };
  }

  private changed(): void {
    // A new snapshot also signals changes to users and test documents to React's external-store hook.
    this.state = { ...this.state };
    this.listeners.forEach((listener) => listener());
  }
}
