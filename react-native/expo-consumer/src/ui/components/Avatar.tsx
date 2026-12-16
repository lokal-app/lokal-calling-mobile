import { useEffect, useState } from 'react';
import { Image, Text, View } from 'react-native';
import { avatarLetter } from '../../presentation/CallPresentation';
import { colors } from '../theme/DemoTheme';

export function Avatar({ name, uri, size = 48, round = false }: { name: string; uri?: string | null; size?: number; round?: boolean }) {
  const [failed, setFailed] = useState(false);
  useEffect(() => setFailed(false), [uri]);
  return <View style={{ width: size, height: size, borderRadius: round ? size / 2 : 14, backgroundColor: colors.navyRaised,
    overflow: 'hidden', alignItems: 'center', justifyContent: 'center' }}>
    {uri && !failed ? <Image source={{ uri }} style={{ width: size, height: size }} onError={() => setFailed(true)} />
      : <Text style={{ color: colors.white, fontSize: size * 0.4, fontWeight: '800' }}>{avatarLetter(name)}</Text>}
  </View>;
}
