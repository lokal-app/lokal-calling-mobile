import { useState } from 'react';
import { ScrollView, Text, View } from 'react-native';
import { demoSession } from '../../sdk/CallingSetup';
import { defaultDocument } from '../../providers/agora/AgoraDocuments';
import { readObject, type TestDocument } from '../../sdk/TestDocuments';
import { displayJson } from '../../presentation/CallPresentation';
import { useDemo } from '../CallingDemoContext';
import { ActionButton, Badge, Card, CodeBlock, Field, Heading } from '../components/DemoControls';
import { layout, mono } from '../theme/DemoTheme';

function DocumentEditor({ document, title, detail }: { document: TestDocument; title: string; detail: string }) {
  const vm = useDemo();
  const defaults = displayJson(defaultDocument(document, vm.setup));
  const edited = demoSession.documents.edits()[document];
  const [editing, setEditing] = useState(false);
  const [draft, setDraft] = useState('');
  const [problem, setProblem] = useState('');
  return <Card><Heading title={title} detail={detail} /><Badge label={edited !== undefined ? "Modified" : "Default"} tone={edited !== undefined ? "info" : "neutral"} />
    {editing ? <><Field label={`${title} JSON`} multiline value={draft} onChangeText={(value) => { setDraft(value); setProblem(''); }} style={{ minHeight: 240, fontFamily: mono, fontSize: 12, lineHeight: 17 }} />
      {problem ? <Text style={layout.error}>Not saved: {problem}</Text> : null}<View style={layout.wrap}>
        <ActionButton label="Format" secondary compact onPress={() => { try { setDraft(displayJson(readObject(draft))); setProblem(''); } catch (error) { setProblem(String(error)); } }} />
        <ActionButton label={`Save ${title.toLowerCase()}`} compact onPress={() => {
          try { if (draft.trim() === defaults.trim()) demoSession.resetDocument(document); else demoSession.saveDocument(document, draft);
            setEditing(false); setProblem(''); } catch (error) { setProblem(error instanceof Error ? error.message : String(error)); }
        }} /><ActionButton label="Cancel" secondary compact onPress={() => { setEditing(false); setProblem(''); }} />
      </View></> : <><CodeBlock value={edited ?? defaults} /><View style={layout.wrap}>
        <ActionButton label={`Edit ${title.toLowerCase()}`} secondary compact onPress={() => { setDraft(edited ?? defaults); setProblem(''); setEditing(true); }} />
        {edited !== undefined ? <ActionButton label={`Reset ${title.toLowerCase()}`} secondary compact onPress={() => demoSession.resetDocument(document)} /> : null}
      </View></>}
  </Card>;
}

export function TestDataPanel() {
  const vm = useDemo();
  return <ScrollView contentContainerStyle={layout.page} keyboardShouldPersistTaps="handled">
    <Text style={layout.muted}>Edit the exact backend documents passed to the SDK. Changes apply to the next operation and stay until reset or a user change.</Text>
    <ActionButton label="Reset all test data" secondary onPress={() => demoSession.resetDocuments()} />
    <DocumentEditor key={`${vm.setup.userId}-connect`} document="connect" title="Connect data" detail="Calling settings and each provider’s login data." />
    <DocumentEditor key={`${vm.setup.userId}-call`} document="call" title="Call data" detail="Provider data, caller identity and metadata. Each call gets a fresh call ID and room. Fields you add to provider_data override the generated values; omit channel_name to use the automatic room." />
    <DocumentEditor key={`${vm.setup.userId}-tokens`} document="tokens" title="Token answer" detail="An edited answer overrides token test modes and automatic generation until reset." />
  </ScrollView>;
}
