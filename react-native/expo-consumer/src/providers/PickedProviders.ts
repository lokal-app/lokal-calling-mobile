import { BACKEND_MODES, type BackendMode } from '../data/DemoSettings.ts';

/**
 * The providers this phone signs in to are kept in the order they were picked. The first is the one on screen: its
 * form, its test data and the header's connection. These work that list out and read it back after a restart.
 */

/** `picked` with `mode` taken out, or put last if it wasn't there. */
export function toggledPick(picked: readonly BackendMode[], mode: BackendMode): BackendMode[] {
  return picked.includes(mode) ? picked.filter((each) => each !== mode) : [...picked, mode];
}

/**
 * The picked providers read from what was saved, keeping only those this build has. Nothing saved picks them all.
 * An older build saved one provider, the one on screen, and signed in to it alone: that reads as it first, then the rest.
 */
export function readPick(saved: unknown, legacy: unknown): BackendMode[] {
  const all = BACKEND_MODES.map(([mode]) => mode);
  if (Array.isArray(saved)) return [...new Set(all.filter((mode) => saved.includes(mode)).sort((a, b) => saved.indexOf(a) - saved.indexOf(b)))];
  const first = all.find((mode) => mode === legacy);
  return first ? [first, ...all.filter((mode) => mode !== first)] : all;
}
