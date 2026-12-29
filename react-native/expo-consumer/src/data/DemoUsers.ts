export type DemoUser = { id: string; name: string };
export type SavedUsers = { added: DemoUser[]; partners: Record<string, string> };

const BUILT_IN: readonly DemoUser[] = [
  { id: '1001', name: 'User A' }, { id: '1002', name: 'User B' },
  { id: '1003', name: 'User C' }, { id: '1004', name: 'User D' },
];
// Maps, not plain objects: a user may be named `toString` or `__proto__`, which a plain object answers for itself.
const PAIRS = new Map([['1001', '1002'], ['1002', '1001'], ['1003', '1004'], ['1004', '1003']]);

export class DemoUsers {
  private added: DemoUser[] = [];
  private partners = new Map<string, string>();

  constructor(saved?: unknown) {
    if (!saved || typeof saved !== 'object') return;
    const value = saved as Partial<SavedUsers>;
    if (Array.isArray(value.added)) {
      for (const user of value.added) {
        if (user && typeof user.id === 'string' && typeof user.name === 'string') {
          try { this.add(user.id, user.name); } catch { /* Ignore an invalid saved user. */ }
        }
      }
    }
    if (value.partners && typeof value.partners === 'object') {
      for (const [user, partner] of Object.entries(value.partners)) {
        if (typeof partner === 'string' && this.has(user) && this.has(partner) && user !== partner) this.partners.set(user, partner);
      }
    }
  }

  list(): DemoUser[] { return [...BUILT_IN, ...this.added]; }
  has(id: string): boolean { return this.list().some((user) => user.id === id); }
  isAdded(id: string): boolean { return this.added.some((user) => user.id === id); }
  nameOf(id: string): string { return this.list().find((user) => user.id === id)?.name ?? `User ${id}`; }

  /** Adds a user, or throws why it can't. `problem` is the caller's own check of the ID. */
  add(id: string, name: string, problem?: (id: string) => string | null): void {
    const trimmed = id.trim();
    if (!trimmed) throw new Error('Enter a user ID.');
    if (this.has(trimmed)) throw new Error(`User ${trimmed} already exists.`);
    const refused = problem?.(trimmed);
    if (refused) throw new Error(refused);
    this.added = [...this.added, { id: trimmed, name: name.trim() || `User ${trimmed}` }];
  }

  remove(id: string): void {
    if (!this.isAdded(id)) return;
    this.added = this.added.filter((user) => user.id !== id);
    this.partners = new Map([...this.partners].filter(([user, partner]) => user !== id && partner !== id));
  }

  partnerOf(id: string): string {
    const saved = this.partners.get(id);
    if (saved && this.has(saved) && saved !== id) return saved;
    return PAIRS.get(id) ?? this.list().find((user) => user.id !== id)?.id ?? '';
  }

  choosePartner(user: string, partner: string): void {
    if (!this.has(user) || !this.has(partner) || user === partner) throw new Error('Choose another test user.');
    this.partners = new Map(this.partners).set(user, partner);
  }

  saved(): SavedUsers { return { added: [...this.added], partners: Object.fromEntries(this.partners) }; }
}
