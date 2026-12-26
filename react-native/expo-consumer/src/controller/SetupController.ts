import type { DemoBackend } from '../backend/DemoBackend';
import { lifetimeText, NO_CREDENTIALS, type CredentialKey, type DemoSettings } from '../data/DemoSettings.ts';
import { providerFor } from '../providers/DemoProvider.ts';
import { isObject } from '../sdk/TestDocuments.ts';
import type { DemoSession } from './DemoSession';

export type StepState = 'waiting' | 'working' | 'done' | 'failed';
export type BackendStep = { kind: 'user' | 'credentials'; title: string; state: StepState; detail: string };
type SetupState = { selected: boolean; steps: BackendStep[] };
type SetupBackend = Pick<DemoBackend, 'connect'>;

export class SetupController {
  private state: SetupState = { selected: false, steps: [] };
  private readonly listeners = new Set<() => void>();
  private readonly session: () => DemoSession;
  private readonly backend: SetupBackend;
  private generation = 0;

  constructor(session: () => DemoSession, backend: SetupBackend) { this.session = session; this.backend = backend; }
  getSnapshot = (): SetupState => this.state;
  subscribe = (listener: () => void): (() => void) => { this.listeners.add(listener); return () => this.listeners.delete(listener); };
  private update(change: Partial<SetupState>): void { this.state = { ...this.state, ...change }; this.listeners.forEach((listener) => listener()); }
  private step(kind: BackendStep['kind'], state: StepState, detail: string): void {
    this.update({ steps: this.state.steps.map((step) => step.kind === kind ? { ...step, state, detail } : step) });
  }

  selectUser = async (id: string): Promise<void> => { this.session().selectUser(id); this.update({ selected: true }); await this.prepare(); };
  deselect = (): void => { this.generation++; this.update({ selected: false, steps: [] }); };
  removeUser = (id: string): void => {
    const session = this.session();
    if (!this.state.selected && session.getSnapshot().userId === id) session.selectUser('1001');
    session.removeUser(id);
  };
  restore = (): void => { if (this.session().hasConnectedIdentity()) this.update({ selected: true }); };

  /** Picks another provider. The user is chosen again, with no credentials. */
  changeMode = (mode: DemoSettings['backendMode']): void => {
    this.generation++;
    this.session().documents.resetAll();
    this.session().update({ backendMode: mode, manualCredentials: false, ...NO_CREDENTIALS });
    this.update({ selected: false, steps: [] });
  };

  /** Picks a provider, or drops it. When the one on screen changes, the user is chosen again, with no credentials. */
  toggleProvider = (mode: DemoSettings['backendMode']): void => {
    // Another provider on screen drops the credentials being made. A second provider leaves them alone.
    if (this.session().toggleProvider(mode)) { this.generation++; this.update({ selected: false, steps: [] }); }
  };

  prepare = async (): Promise<void> => {
    const setup = this.session().getSnapshot();
    const epoch = ++this.generation;
    const provider = providerFor(setup.backendMode);
    this.update({ steps: [
      { kind: 'user', title: `User on ${provider.name}`, state: 'done', detail: 'No setup needed' },
      { kind: 'credentials', title: 'Token', state: 'waiting', detail: 'Waiting for the user' },
    ] });
    try {
      if (setup.manualCredentials) { this.step('credentials', 'done', 'Entered by hand'); return; }
      this.step('credentials', 'working', 'Issuing…');
      const result = await this.backend.connect(setup);
      if (epoch !== this.generation) return;
      const entry = Array.isArray(result.providers) ? result.providers[0] : null;
      const data = isObject(entry) && isObject(entry.provider_data) ? entry.provider_data : {};
      this.session().update(provider.readCredentials(data));
      this.step('credentials', 'done', `Issued, lasts ${lifetimeText(setup.lifetime)}`);
    } catch (error) {
      if (epoch === this.generation) this.step('credentials', 'failed', String(error));
    }
  };

  /** Runs the setup steps again, after one failed. */
  retry = async (): Promise<void> => this.prepare();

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
  /** Changes one field. A changed setting, such as Agora's channel, asks the backend for new credentials. */
  edit = (key: CredentialKey, value: string): void => {
    const session = this.session();
    session.update({ [key]: value });
    const setup = session.getSnapshot();
    const setting = providerFor(setup.backendMode).fields(setup).some((field) => field.key === key && field.setting);
    if (setting && this.state.selected && !setup.manualCredentials) void this.prepare();
  };
  problem = (): string | null => {
    const setup = this.session().getSnapshot();
    if (this.state.steps.some((step) => step.state === 'working')) return 'Wait for the backend steps to finish.';
    return providerFor(setup.backendMode).missingCredentials(setup) ? 'Get credentials from the backend or enter them manually.' : null;
  };
}
