import { useEffect, useState } from 'react';
import { ActivityIndicator, StatusBar, Text, View } from 'react-native';
import { SafeAreaProvider } from 'react-native-safe-area-context';
import { demoReady } from './sdk/CallingSetup';
import { CallingDemoProvider } from './ui/CallingDemoContext';
import { CallingNavigator } from './navigation/CallingNavigator';
import { colors } from './ui/theme/DemoTheme';

export default function App() {
  const [ready, setReady] = useState(false);
  useEffect(() => {
    let mounted = true;
    void demoReady.then(() => { if (mounted) setReady(true); });
    return () => { mounted = false; };
  }, []);
  return <SafeAreaProvider><StatusBar barStyle="light-content" backgroundColor={colors.navy} />
    {ready ? <CallingDemoProvider><CallingNavigator /></CallingDemoProvider>
      : <View style={{ flex: 1, backgroundColor: colors.navy, alignItems: 'center', justifyContent: 'center', gap: 16 }}>
        <ActivityIndicator color={colors.white} /><Text style={{ color: colors.onNavy }}>Loading RN demo…</Text></View>}
  </SafeAreaProvider>;
}
