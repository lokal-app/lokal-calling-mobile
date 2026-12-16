import { useEffect, useRef, useState, type ReactNode } from 'react';
import { Pressable, Text, View } from 'react-native';
import { rawText, utcTime } from '../../timeline/DemoTimeline';
import { Card, CodeBlock } from '../components/DemoControls';
import { colors, layout, mono } from '../theme/DemoTheme';
import { CopyAction } from './CopyAction';

export function ValueCard({ title, detail, value, input, at, empty = 'Nothing yet.', children }:
  { title: string; detail: string; value: unknown; input?: unknown; at?: number; empty?: string; children?: ReactNode }) {
  const [shown, setShown] = useState(true);
  const [changed, setChanged] = useState(false);
  const serialized = rawText(value);
  const previous = useRef(serialized);
  useEffect(() => {
    if (previous.current === serialized) return;
    previous.current = serialized;
    setChanged(true);
    const timer = setTimeout(() => setChanged(false), 3000);
    return () => clearTimeout(timer);
  }, [serialized]);
  return <Card style={{ borderColor: changed ? colors.blue : colors.line }}>
    <Text style={{ color: colors.ink, fontFamily: mono, fontSize: 13, fontWeight: '700' }}>{title}</Text>
    <Text style={[layout.muted, changed && { color: colors.blue }]}>{changed ? 'Changed just now' : detail}</Text>
    {children}
    {value === null || value === undefined ? <Text style={layout.muted}>{empty}</Text> : <>
      <View style={layout.wrap}><Pressable accessibilityRole="button" accessibilityLabel={`${shown ? 'Hide' : 'Show'} raw ${title}`}
        onPress={() => setShown(!shown)} style={{ minHeight: 40, paddingVertical: 10, justifyContent: 'center' }}>
        <Text style={{ color: colors.blue, fontSize: 12, fontWeight: '700' }}>{shown ? 'Hide raw' : 'Show raw'}</Text></Pressable>
        <CopyAction label={`Copy ${title}`} text={() => input === undefined ? serialized : `${rawText(input)}\n\n${serialized}`} />
        {at !== undefined ? <Text style={[layout.muted, { fontFamily: mono, fontSize: 10 }]}>at {utcTime(at)} UTC</Text> : null}</View>
      {shown ? <>{input !== undefined ? <><Text style={layout.muted}>Submitted input</Text><CodeBlock value={input} /><Text style={layout.muted}>Output</Text></> : null}
        <CodeBlock value={value} /></> : null}
    </>}
  </Card>;
}
