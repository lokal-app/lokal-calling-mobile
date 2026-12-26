// What each key of a provider's own numbers means, as the guides say. The Compose demo has the same list.
export const providerKeyMeanings: Record<string, string> = {
  agora_call_id: "Agora's own ID for the call, which its console and its support know it by.",
  mos_average: "Agora's score for the other person's sound, from 1 to 5, on average. Above 4 is excellent; below 3 is poor.",
  mos_worst: "The worst of Agora's scores for the other person's sound, from 1 to 5.",
  frozen_millis: "How long the other person's sound was frozen, in all.",
  end_to_end_delay_millis: "The average time from the other person's microphone to this phone's speaker.",
  audio_loss_percent: "The average loss of the other person's sound as heard, after Agora's repairs.",
  jitter_buffer_delay_millis: 'The average delay Agora added to smooth the sound.',
  worst_network_grade: "Agora's worst grade for this phone's network, from 1 (excellent) to 6 (down).",
  frozen_percent: "The share of the time the other person's sound was stuck, as Agora last reported it.",
  poor_sound_reasons: "Why Agora found the other person's sound poor at any time: their_network, own_network, weak_signal, wifi_and_bluetooth.",
  network_delay_millis: "The average delay of the other person's sound on the network alone.",
  network_changes: 'How many times the kind of network changed during the call.',
  gateway_round_trip_millis: "The average round trip to the phone's own router.",
  cpu_app_percent: "How much of the phone's processor the app used, on average and at most.",
  cpu_app_percent_worst: "How much of the phone's processor the app used, on average and at most.",
  cpu_total_percent: "How busy the phone's processor was in all, on average and at most.",
  cpu_total_percent_worst: "How busy the phone's processor was in all, on average and at most.",
  memory_app_percent: "The average share of the phone's memory the app used.",
  memory_app_megabytes: 'How much memory the app used, on average.',
  memory_app_megabytes_worst: 'The most memory the app used at one time.',
  memory_total_percent: "How full the phone's memory was in all, on average.",
  send_codec: "Agora's own number for the codec this phone sent its sound with.",
  send_sample_rate: 'The sample rate of the sound this phone sent, in hertz.',
  audio_device_delay_millis: "The average delay in this phone's own microphone and speaker.",
  first_audio_millis: "How long after joining the call this phone first played the other person's sound.",
  session_id: "Stream's own ID for this phone's part in the call, which its dashboard knows it by.",
  sfu: "Stream's audio server the call ran on: its address on Android, its name on iOS.",
  jitter_millis: "How unevenly the other person's sound arrived, on average.",
  jitter_millis_worst: "How unevenly the other person's sound arrived, at its worst.",
  stats_reports: 'How many reports the network numbers come from.',
  call_session_id: "Stream's own ID for the call's session, which its dashboard and its call reports know the call by.",
  sfus: 'Every audio server this phone used in the call, in order. More than one means the call moved.',
  sfu_count: 'How many audio servers this phone used in the call.',
  max_participants: 'The most people in the call at once, as this phone saw it, its own user included.',
  relayed: "Whether this phone's sound went through a relay (TURN) at any time.",
  relay_protocol: 'The protocol to that relay: udp, tcp or tls.',
  network_type: "The phone's kind of network, as the provider names it: wifi, cellular, 4g and so on.",
  concealed_audio_percent: "How much of the other person's sound WebRTC made up, because its packets were lost or late.",
  concealment_events: "How many times the phone made up sound for the other person's lost or late sound.",
  jitter_buffer_millis: 'The average delay WebRTC added to smooth the sound.',
};

/** A number cut to two decimal places, as the cards show it. Other values as they are. */
export function shortValue(value: unknown): string {
  if (typeof value === 'number') return String(Number.isInteger(value) ? value : Math.round(value * 100) / 100);
  if (Array.isArray(value)) return value.map(shortValue).join(', ');
  if (value !== null && typeof value === 'object') return JSON.stringify(value);
  return String(value);
}
