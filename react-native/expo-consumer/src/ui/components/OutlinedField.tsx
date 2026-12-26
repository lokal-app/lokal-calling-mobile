import { useState } from 'react';
import { Text, TextInput, View, type TextInputProps } from 'react-native';
import { colors } from '../theme/DemoTheme';

/**
 * A text field with an outline, as the Compose demo's fields are. Its label sits in the field while it is empty, and
 * moves up onto the outline once it has text or the cursor. `surface` is the colour behind the field, which the
 * label covers the outline with.
 */
export function OutlinedField({ label, surface = colors.paper, multiline, ...props }: TextInputProps & { label: string; surface?: string }) {
  const [focused, setFocused] = useState(false);
  const raised = focused || Boolean(props.value);
  // A thicker outline with the cursor in it. The padding makes up for it, so the text doesn't move.
  const line = focused ? 2 : 1;
  return <View style={{ paddingTop: 8 }}>
    <View style={{ minHeight: 56, borderRadius: 12, borderWidth: line, borderColor: focused ? colors.blue : colors.fieldLine, justifyContent: 'center' }}>
      <TextInput accessibilityLabel={label} autoCapitalize="none" autoCorrect={false} multiline={multiline} {...props}
        onFocus={(event) => { setFocused(true); props.onFocus?.(event); }} onBlur={(event) => { setFocused(false); props.onBlur?.(event); }}
        style={[{ paddingHorizontal: 16 - line, paddingVertical: 14 - line, color: colors.ink, fontSize: 16, lineHeight: 24 },
          // Long values such as tokens: two lines at least, three at most, and the rest scrolls.
          multiline && { minHeight: 76 - 2 * line, maxHeight: 100 - 2 * line, textAlignVertical: 'top' }, props.style]} />
    </View>
    <Text pointerEvents="none" numberOfLines={1} style={raised
      ? { position: 'absolute', top: 0, left: 12, maxWidth: '90%', paddingHorizontal: 4, backgroundColor: surface, color: focused ? colors.blue : colors.chipText, fontSize: 12, lineHeight: 16 }
      : { position: 'absolute', top: 24, left: 16, right: 16, color: colors.chipText, fontSize: 16, lineHeight: 24 }}>{label}</Text>
  </View>;
}
