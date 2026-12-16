import AsyncStorage from '@react-native-async-storage/async-storage';

const KEY = '@lokal/rn-calling-demo/session';
let writes: Promise<void> = Promise.resolve();

export async function loadDemo(): Promise<unknown> {
  const saved = await AsyncStorage.getItem(KEY);
  if (saved === null) return undefined;
  try { return JSON.parse(saved); } catch { return undefined; }
}

export function saveDemo(value: object): Promise<void> {
  const text = JSON.stringify(value);
  // Preserve write order when several UI choices change before the previous write finishes.
  writes = writes.catch(() => {}).then(() => AsyncStorage.setItem(KEY, text));
  return writes;
}
