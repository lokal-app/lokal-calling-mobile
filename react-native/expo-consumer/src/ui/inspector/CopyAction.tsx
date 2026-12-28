import { useEffect, useRef, useState } from 'react';
import { setStringAsync } from 'expo-clipboard';
import { Pressable, Text } from 'react-native';
import { colors } from '../theme/DemoTheme';

/** [full] shows the whole [label], not just "Copy". */
export function CopyAction({ text, label = 'Copy', full = false }: { text: () => string; label?: string; full?: boolean }) {
  const [status, setStatus] = useState('');
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  useEffect(() => () => { if (timer.current) clearTimeout(timer.current); }, []);
  return <Pressable accessibilityRole="button" accessibilityLabel={label} onPress={() => {
    void setStringAsync(text()).then((copied) => setStatus(copied ? 'Copied' : 'Copy failed')).catch(() => setStatus('Copy failed'))
      .finally(() => { if (timer.current) clearTimeout(timer.current); timer.current = setTimeout(() => setStatus(''), 2000); });
  }} style={{ minHeight: 40, paddingVertical: 10, paddingHorizontal: 8, justifyContent: 'center' }}>
    <Text style={{ color: colors.blue, fontSize: 12, fontWeight: '700' }}>{status || (!full && label.startsWith('Copy ') && label !== 'Copy all' ? 'Copy' : label)}</Text>
  </Pressable>;
}
