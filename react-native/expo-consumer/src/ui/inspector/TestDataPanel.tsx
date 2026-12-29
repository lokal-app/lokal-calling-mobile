import { useState } from 'react';
import { ScrollView, Text, TextInput, View } from 'react-native';
import { demoSession } from '../../sdk/CallingSetup';
import { defaultDocument } from '../../providers/DemoDocuments';
import { readObject, type TestDocument } from '../../sdk/TestDocuments';
import { displayJson } from '../../presentation/CallPresentation';
import { useDemo } from '../CallingDemoContext';
import { CodeBlock, DemoButton, SectionHeading, StatusChip, TextAction } from '../components/DemoControls';
import { colors, mono } from '../theme/DemoTheme';

const documents: { document: TestDocument; title: string; about: string }[] = [
  { document: 'connect', title: 'Connect data', about: "What the backend answers for a connect: calling settings, and each provider with its data for this user, such as the login token. An edited one keeps its own settings, so the State panel's sample limit and step mode don't change it until it is reset. The refused-token switch still applies." },
  { document: 'call', title: 'Call data', about: "What the backend answers for a call: the provider's data, whether a push wakes the callee, and metadata for the other phone. A fresh call ID and the provider are added each time." },
  { document: 'tokens', title: 'Token answer', about: 'What the demo answers when the SDK asks for fresh tokens.' },
];

/** One document: its default or edited JSON, and an editor that only saves valid JSON. */
function DocumentCard({ document, title, about }: { document: TestDocument; title: string; about: string }) {
  const vm = useDemo();
  const defaults = displayJson(defaultDocument(document, vm.setup));
  const edited = demoSession.documents.edits()[document];
  const current = edited === undefined ? defaults : displayJson(edited);
  const [editing, setEditing] = useState(false);
  const [draft, setDraft] = useState('');
  const [problem, setProblem] = useState('');
  const why = (error: unknown) => error instanceof Error ? error.message : String(error);
  return <View style={{ borderRadius: 18, borderWidth: 1, borderColor: colors.line, backgroundColor: colors.white, padding: 16 }}>
    <View style={{ flexDirection: 'row', alignItems: 'center' }}>
      <Text accessibilityRole="header" style={{ flex: 1, color: colors.ink, fontSize: 16, fontWeight: '700' }}>{title}</Text>
      <StatusChip label={edited !== undefined ? 'Modified' : 'Default'} tone={edited !== undefined ? 'info' : 'neutral'} /></View>
    <Text style={{ marginTop: 4, color: colors.muted, fontSize: 12, lineHeight: 17 }}>{about}</Text>
    {editing ? <>
      <TextInput accessibilityLabel={`${title} JSON`} multiline autoCapitalize="none" autoCorrect={false} value={draft} onChangeText={(value) => { setDraft(value); setProblem(''); }}
        style={{ marginTop: 12, minHeight: 120, borderRadius: 12, borderWidth: 1, borderColor: problem ? colors.red : colors.line, padding: 12, textAlignVertical: 'top',
          color: colors.ink, fontFamily: mono, fontSize: 12, lineHeight: 17 }} />
      {problem ? <Text style={{ marginTop: 6, color: colors.red, fontSize: 12, lineHeight: 17 }}>Not saved: {problem}</Text> : null}
      {/* Indents the draft, or says why it can't be read. */}
      <View style={{ alignItems: 'flex-start', marginLeft: -8 }}><TextAction label="Format" name={`Format ${title.toLowerCase()}`}
        onPress={() => { try { setDraft(displayJson(readObject(draft))); setProblem(''); } catch (error) { setProblem(why(error)); } }} /></View>
      <View style={{ flexDirection: 'row', gap: 10 }}>
        <DemoButton label="Save" name={`Save ${title.toLowerCase()}`} onPress={() => {
          // Saving the default text is the same as resetting.
          try { if (draft.trim() === defaults.trim()) demoSession.resetDocument(document); else demoSession.saveDocument(document, draft);
            setEditing(false); setProblem(''); } catch (error) { setProblem(why(error)); }
        }} />
        <DemoButton label="Cancel" secondary onPress={() => { setEditing(false); setProblem(''); }} /></View>
    </> : <>
      <View style={{ marginTop: 6 }}><CodeBlock value={current} /></View>
      <View style={{ flexDirection: 'row', gap: 10, marginTop: 12 }}>
        <DemoButton label="Edit" secondary name={`Edit ${title.toLowerCase()}`} onPress={() => { setDraft(current); setProblem(''); setEditing(true); }} />
        {edited !== undefined ? <DemoButton label="Reset" secondary name={`Reset ${title.toLowerCase()}`} onPress={() => demoSession.resetDocument(document)} /> : null}</View>
    </>}
  </View>;
}

/**
 * The JSON the demo's answers are made from, editable. Edits apply to the next connect, call or token request, so a bad token
 * answer, say, can be tried in the middle of a call.
 */
export function TestDataPanel() {
  const vm = useDemo();
  const edited = Object.keys(demoSession.documents.edits()).length > 0;
  return <ScrollView contentContainerStyle={{ paddingHorizontal: 16, paddingTop: 12, paddingBottom: 16, gap: 12 }} keyboardShouldPersistTaps="handled">
    <SectionHeading title="Test data" copy="The JSON the demo answers with, before the State panel's switches and a call's own ID are applied. Edits apply to the next connect, call or token request."
      trailing={edited ? <TextAction label="Reset all" name="Reset all test data" onPress={() => demoSession.resetDocuments()} /> : undefined} />
    {documents.map((one) => <DocumentCard key={`${vm.setup.userId}-${one.document}`} {...one} />)}
  </ScrollView>;
}
