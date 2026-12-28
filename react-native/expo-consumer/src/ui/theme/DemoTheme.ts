import { Platform, StyleSheet } from 'react-native';

export const colors = {
  ink: '#111827', body: '#344054', muted: '#667085', paper: '#F5F7FA', white: '#FFFFFF', line: '#D8DEE8',
  navy: '#101C3A', navyRaised: '#22345E', navyLine: '#34466D', blue: '#2854C5', blueSoft: '#E9EFFF', blueBorder: '#B9C7EA',
  green: '#147A55', greenSoft: '#E5F5EE', amber: '#9A6700', amberSoft: '#FFF4D6', red: '#B42318', redSoft: '#FEECEB',
  onNavy: '#E6ECFF', onNavyMuted: '#93A4CB', code: '#DDE6FF', answer: '#1E9E5A',
  // A picked chip and a text field's outline, in the colours the Compose demo's Material 3 widgets have.
  lilac: '#E8DEF8', onLilac: '#1D192B', chipLine: '#CAC4D0', chipText: '#49454F', fieldLine: '#79747E',
};
export const mono = Platform.OS === 'ios' ? 'Menlo' : 'monospace';
export const layout = StyleSheet.create({
  page: { padding: 20, gap: 14, paddingBottom: 32 }, row: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  wrap: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 }, grow: { flex: 1 },
  title: { fontSize: 18, lineHeight: 24, fontWeight: '700', color: colors.ink },
  body: { fontSize: 14, lineHeight: 20, color: colors.body }, muted: { fontSize: 12, lineHeight: 18, color: colors.muted },
  error: { fontSize: 13, lineHeight: 19, color: colors.red },
});
