import type { DemoBackend } from '../backend/DemoBackend';
import type { DemoSettings } from '../data/DemoSettings';
import { isObject } from '../sdk/TestDocuments.ts';
import type { DemoSession } from './DemoSession';

export type StepState = 'waiting' | 'working' | 'done' | 'needed' | 'failed';
export type BackendStep = { kind: 'user' | 'credentials' | 'call'; title: string; state: StepState; detail: string };
export type UserStatus = { state: 'checking' | 'creating' | 'ready' | 'missing' | 'failed'; detail?: string };
type SetupState = { selected: boolean; steps: BackendStep[]; statuses: Record<string, UserStatus> };
type SetupBackend = Pick<DemoBackend, 'connect' | 'createUser' | 'userReady'>;

export class SetupController {
  private state: SetupState = { selected: false, steps: [], statuses: {} };
  private readonly listeners = new Set<() => void>();
  private readonly session: () => DemoSession;
  private readonly backend: SetupBackend;
  private generation = 0;
  private modeEpoch = 0;
  private readonly statusRequests = new Map<string, number>();
  /** The user whose creation failed last, so Retry creates it again instead of only checking. */
  private failedCreation: string | null = null;

  constructor(session: () => DemoSession, backend: SetupBackend) { this.session = session; this.backend = backend; }
  getSnapshot = (): SetupState => this.state;
  subscribe = (listener: () => void): (() => void) => { this.listeners.add(listener); return () => this.listeners.delete(listener); };
  private update(change: Partial<SetupState>): void { this.state = { ...this.state, ...change }; this.listeners.forEach((listener) => listener()); }
  private step(kind: BackendStep['kind'], state: StepState, detail: string): void {
    this.update({ steps: this.state.steps.map((step) => step.kind === kind ? { ...step, state, detail } : step) });
  }
  private status(id: string, value: UserStatus): void { this.update({ statuses: { ...this.state.statuses, [id]: value } }); }
  private beginStatus(id: string): () => boolean {
    const mode = this.modeEpoch;
    const request = (this.statusRequests.get(id) ?? 0) + 1;
    this.statusRequests.set(id, request);
    return () => mode === this.modeEpoch && request === this.statusRequests.get(id);
  }

  selectUser = async (id: string): Promise<void> => { this.session().selectUser(id); this.update({ selected: true }); await this.prepare(); };
  deselect = (): void => { this.generation++; this.update({ selected: false, steps: [] }); };
  removeUser = (id: string): void => {
    const session = this.session();
    if (!this.state.selected && session.getSnapshot().userId === id) session.selectUser('1001');
    session.removeUser(id);
  };
  restore = (): void => { if (this.session().hasConnectedIdentity()) this.update({ selected: true }); };

  changeMode = (mode: DemoSettings['backendMode']): void => {
    this.generation++;
    this.modeEpoch++;
    this.session().documents.resetAll();
    this.session().update({ backendMode: mode, manualCredentials: false, appId: '', rtmToken: '', rtcToken: '' });
    this.failedCreation = null;
    this.update({ selected: false, steps: [], statuses: {} });
    if (mode === 'agora-strict') void this.checkUsers();
  };

  checkUsers = async (): Promise<void> => {
    const settings = this.session().getSnapshot();
    if (settings.backendMode !== 'agora-strict') return;
    await Promise.all(this.session().users.list().map(async ({ id }) => {
      const current = this.beginStatus(id);
      this.status(id, { state: 'checking' });
      try {
        const answer = await this.backend.userReady({ ...settings, userId: id });
        if (current()) this.status(id, { state: answer.ready === true ? 'ready' : 'missing' });
      } catch (error) { if (current()) this.status(id, { state: 'failed', detail: String(error) }); }
    }));
  };

  createUser = async (id: string): Promise<void> => {
    const setup = { ...this.session().getSnapshot(), userId: id };
    const current = this.beginStatus(id);
    const mode = this.modeEpoch;
    this.status(id, { state: 'creating' });
    if (this.state.selected && this.session().getSnapshot().userId === id) this.step('user', 'working', 'Creating…');
    try {
      await this.backend.createUser(setup);
      // The user exists now, whatever a newer status check answers: only another backend mode makes this stale.
      if (mode !== this.modeEpoch) return;
      this.beginStatus(id);
      if (this.failedCreation === id) this.failedCreation = null;
      this.status(id, { state: 'ready' });
      if (this.state.selected && this.session().getSnapshot().userId === id) await this.prepare();
    } catch (error) {
      if (current()) {
        this.failedCreation = id;
        this.status(id, { state: 'failed', detail: String(error) });
        if (this.state.selected && this.session().getSnapshot().userId === id) this.step('user', 'failed', String(error));
      }
    }
  };

  prepare = async (): Promise<void> => {
    const setup = this.session().getSnapshot();
    const epoch = ++this.generation;
    const strict = setup.backendMode === 'agora-strict';
    let activeStep: 'user' | 'credentials' = strict ? 'user' : 'credentials';
    this.update({ steps: [
      { kind: 'user', title: 'User on Agora', state: strict ? 'working' : 'done', detail: strict ? 'Checking…' : 'No setup needed' },
      { kind: 'credentials', title: 'Token', state: 'waiting', detail: 'Waiting for the user' },
      { kind: 'call', title: 'Room', state: 'waiting', detail: 'Made automatically when you call' },
    ] });
    try {
      if (strict) {
        const current = this.beginStatus(setup.userId);
        this.status(setup.userId, { state: 'checking' });
        let result: Record<string, unknown>;
        try {
          result = await this.backend.userReady(setup);
          if (current()) this.status(setup.userId, { state: result.ready === true ? 'ready' : 'missing' });
        } catch (error) {
          if (current()) this.status(setup.userId, { state: 'failed', detail: String(error) });
          throw error;
        }
        if (epoch !== this.generation) return;
        this.step('user', result.ready === true ? 'done' : 'needed', result.ready === true ? 'Created' : 'Create this user first');
        if (result.ready !== true) return;
      }
      activeStep = 'credentials';
      if (setup.manualCredentials) { this.step('credentials', 'done', 'Entered by hand'); return; }
      this.step('credentials', 'working', 'Issuing…');
      const result = await this.backend.connect(setup);
      if (epoch !== this.generation) return;
      const provider = Array.isArray(result.providers) ? result.providers[0] : null;
      const data = isObject(provider) && isObject(provider.provider_data) ? provider.provider_data : {};
      if (typeof data.app_id !== 'string' || typeof data.rtm_token !== 'string') throw new Error('The backend returned no App ID or token.');
      this.session().update({ appId: data.app_id, rtmToken: data.rtm_token, rtcToken: data.rtm_token });
      this.step('credentials', 'done', `Issued, lasts ${Math.round(setup.lifetime / 60)} min`);
    } catch (error) {
      if (epoch === this.generation) {
        this.step(activeStep, 'failed', String(error));
        if (activeStep === 'user') this.status(setup.userId, { state: 'failed', detail: String(error) });
      }
    }
  };

  /** Runs the failed job again: the selected user's creation if that failed, else the setup steps. */
  retry = async (): Promise<void> => {
    const id = this.session().getSnapshot().userId;
    return this.failedCreation === id ? this.createUser(id) : this.prepare();
  };

  refresh = async (): Promise<void> => {
    this.session().documents.reset('tokens');
    this.session().update({ manualCredentials: false });
    await this.prepare();
  };
  setLifetime = (seconds: number): void => { this.session().setLifetime(seconds); if (this.state.selected) void this.prepare(); };
  setManual = (manualCredentials: boolean): void => {
    this.session().documents.reset('tokens');
    this.session().update({ manualCredentials });
    void this.prepare();
  };
  edit = (key: 'appId' | 'rtmToken' | 'rtcToken' | 'channel', value: string): void => {
    this.session().update({ [key]: value });
  };
  problem = (): string | null => {
    const setup = this.session().getSnapshot();
    if (setup.backendMode === 'agora-strict' && this.state.statuses[setup.userId]?.state !== 'ready') return 'Create this user on the backend first.';
    if (this.state.steps.some((step) => step.state === 'working')) return 'Wait for the backend steps to finish.';
    return !setup.appId.trim() || !setup.rtmToken.trim() ? 'Get credentials from the backend or enter them manually.' : null;
  };
}
