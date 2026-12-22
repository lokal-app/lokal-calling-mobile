import { useState } from 'react';
import { Modal, Pressable, ScrollView, Text, useWindowDimensions, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { callController, demoSession } from '../../sdk/CallingSetup';
import { callText } from '../../presentation/CallPresentation';
import { providerOfCode } from '../../providers/DemoProvider';
import { useCallSeconds } from '../hooks/useCallSeconds';
import { useDemo } from '../CallingDemoContext';
import { colors, layout, mono } from '../theme/DemoTheme';
import { Avatar } from '../components/Avatar';
import { CallIcon, type CallIconName } from '../components/CallIcon';

function RoundButton({ label, icon, onPress, on = false, color = colors.navyRaised, large = false, disabled = false }:
  { label: string; icon: CallIconName; onPress: () => void; on?: boolean; color?: string; large?: boolean; disabled?: boolean }) {
  const size = large ? 72 : 64;
  return <Pressable accessibilityRole="button" accessibilityLabel={label} accessibilityState={{ disabled, selected: on }} disabled={disabled}
    onPress={onPress} style={({ pressed }) => ({ alignItems: 'center', gap: 8, padding: 8, opacity: disabled ? 0.4 : pressed ? 0.65 : 1, minWidth: 90 })}>
    <View style={{ width: size, height: size, borderRadius: size / 2, backgroundColor: on ? colors.white : color, alignItems: 'center', justifyContent: 'center' }}>
      <CallIcon name={icon} color={on ? colors.navy : colors.white} size={size * 0.45} /></View>
    <Text style={{ fontSize: 13, fontWeight: '600', color: colors.onNavy, maxWidth: 140, textAlign: 'center' }}>{label}</Text>
  </Pressable>;
}

export function ActiveCallScreen({ onBack }: { onBack: () => void }) {
  const vm = useDemo();
  const seconds = useCallSeconds(vm.state);
  const insets = useSafeAreaInsets();
  // Landscape: the caller beside the buttons, smaller, so every button shows without scrolling.
  const dimensions = useWindowDimensions();
  const wide = dimensions.width > dimensions.height;
  const [audioOpen, setAudioOpen] = useState(false);
  const actualCall = vm.actualState.status.type === 'ongoing' ? vm.call : null;
  const incoming = actualCall?.context.direction === 'INCOMING';
  const peer = actualCall?.context.call.providerData.peer_id ?? actualCall?.context.call.providerData.caller_id ?? vm.setup.partnerId;
  const peerName = incoming && vm.caller?.name ? vm.caller.name : demoSession.users.nameOf(String(peer));
  const phase = vm.state.status.type === 'ongoing' ? vm.state.status.phase : null;
  const command = (name: string, action: () => unknown | Promise<unknown>) => { void vm.run(name, action, actualCall?.callId); };
  const devices = vm.state.audioDevices;
  const twoRoutes = devices.length === 2 && devices.some((device) => device.route === 'EARPIECE') && devices.some((device) => device.route === 'SPEAKER');
  const speaker = vm.state.audioRoute === 'SPEAKER';
  const audioLabel = devices.length === 1 ? devices[0].name ?? devices[0].route.toLowerCase().replaceAll('_', ' ') : twoRoutes ? speaker ? 'Speaker on' : 'Speaker off'
    : devices.find((device) => device.route === vm.state.audioRoute)?.name ?? vm.state.audioRoute.toLowerCase().replaceAll('_', ' ');
  return <View style={{ flex: 1, backgroundColor: colors.navy }}><ScrollView contentContainerStyle={{ flexGrow: 1, paddingTop: insets.top + (wide ? 0 : 8),
    paddingLeft: 24 + insets.left, paddingRight: 24 + insets.right, paddingBottom: wide ? 8 : 24, justifyContent: 'space-between', gap: wide ? 8 : 24 }}>
    <View style={layout.row}><Pressable accessibilityRole="button" accessibilityLabel="Back" onPress={onBack} style={{ paddingVertical: wide ? 10 : 16 }}>
      <Text style={{ color: colors.onNavy, fontWeight: '700' }}>‹ Back</Text></Pressable>
      <Text style={{ color: colors.onNavyMuted, flex: 1, textAlign: 'right', fontSize: 13 }}>Lokal Calling SDK · RN</Text></View>
    <View style={wide ? { flex: 1, flexDirection: 'row', alignItems: 'center', gap: 24 } : { flex: 1, justifyContent: 'space-between', gap: 24 }}>
    <View style={{ alignItems: 'center', gap: wide ? 6 : 10, paddingVertical: wide ? 0 : 12, flex: wide ? 2 : undefined }}>
      <Avatar name={peerName} uri={incoming ? vm.caller?.imageUrl : null} size={wide ? 72 : 120} round />
      <Text style={{ fontSize: wide ? 22 : 30, lineHeight: wide ? 28 : 36, fontWeight: '800', color: colors.white, textAlign: 'center', marginTop: wide ? 4 : 10 }}>{peerName}</Text>
      <Text accessibilityLiveRegion="polite" style={{ color: colors.onNavy, fontSize: 16, textAlign: 'center' }}>{callText(vm.state, vm.inspection.preparingCall, seconds)}</Text>
      {vm.state.microphoneMuted ? <Text style={{ color: '#FFD58A' }}>Microphone muted</Text> : null}
      {actualCall ? <Text style={{ color: colors.onNavyMuted, fontFamily: mono, fontSize: 10, textAlign: 'center' }}>
        {incoming ? 'incoming' : 'outgoing'} call {actualCall.callId}</Text> : null}</View>
    <View style={wide ? { flex: 3, flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', justifyContent: 'center', gap: 8 } : { alignItems: 'center', gap: 20 }}>
      {phase !== 'PREPARING' && phase !== null ? <View style={{ flexDirection: 'row', gap: wide ? 8 : 28 }}>
      <RoundButton label={vm.state.microphoneMuted ? 'Unmute' : 'Mute'} icon={vm.state.microphoneMuted ? 'MicOff' : 'Mic'} on={vm.state.microphoneMuted}
        onPress={() => command('microphone.toggle()', () => actualCall?.microphone.toggle())} />
      <RoundButton label={audioLabel} icon="Speaker" on={vm.state.audioRoute !== 'EARPIECE'} disabled={devices.length < 2}
        onPress={() => twoRoutes ? command('audio.select()', () => actualCall?.audio.select(speaker ? 'EARPIECE' : 'SPEAKER')) : setAudioOpen(true)} />
    </View> : null}
      {phase === 'INCOMING' ? <View style={{ flexDirection: 'row', gap: wide ? 8 : 40 }}>
        <RoundButton label="Decline" icon="CallEnd" color={colors.red} large onPress={() => command('reject()', () => actualCall?.reject())} />
        <RoundButton label="Accept call" icon="Call" color={colors.answer} large onPress={() => command('accept()', () => actualCall?.accept())} /></View>
        : <RoundButton label={phase === 'PREPARING' || phase === 'OUTGOING' ? 'Cancel call' : 'End call'} icon="CallEnd" color={colors.red} large
          onPress={() => command('hangup()', () => { callController.cancelPreparation(); return actualCall?.hangup(); })} />}
      {/* Plays the backend, for providers whose backend can end a call. Shown while the call rings too, but not while it
          is being created: the provider has no call yet for the backend to end. */}
      {actualCall && phase !== null && phase !== 'PREPARING' && providerOfCode(actualCall.context.call.provider)?.backend.endCall ? <Pressable accessibilityRole="button" accessibilityLabel="End as backend"
        onPress={() => command('backend end call', () => callController.endAsBackend(actualCall))} style={{ minHeight: 44, paddingHorizontal: 16, justifyContent: 'center' }}>
        <Text style={{ color: colors.onNavy, fontSize: 14 }}>End as backend</Text></Pressable> : null}
    </View></View>
  </ScrollView>
    <Modal visible={audioOpen} transparent animationType="fade" onRequestClose={() => setAudioOpen(false)}>
      <Pressable onPress={() => setAudioOpen(false)} style={{ flex: 1, backgroundColor: '#0008', justifyContent: 'center', padding: 28 }}>
        <View style={{ borderRadius: 18, backgroundColor: colors.white, padding: 20, gap: 4 }}><Text style={layout.title}>Call audio</Text>
          {devices.map((device) => <Pressable key={device.route} accessibilityRole="button" onPress={() => { setAudioOpen(false); command('audio.select()', () => actualCall?.audio.select(device.route)); }} style={{ paddingVertical: 16 }}>
            <Text style={layout.body}>{device.route === vm.state.audioRoute ? '✓  ' : ''}{device.name ?? device.route.toLowerCase().replaceAll('_', ' ')}</Text></Pressable>)}</View>
      </Pressable>
    </Modal>
  </View>;
}
