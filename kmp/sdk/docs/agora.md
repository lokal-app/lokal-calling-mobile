# The Agora provider

What the Agora provider needs from the app and the backend.

## Agora

**Connect data** (`provider_data` in the connect data's `providers` entry for `agora`):

```json
{
  "app_id": "<Agora App ID>",
  "user_id": 1001,
  "rtm_token": "<signaling token>",
  "server_id": "server"
}
```

`server_id` is optional: the Signaling user your backend sends from (see [Messages from your backend](backend-contract.md#messages-from-your-backend)), such as `"server"`, as in Agora's REST path `/rtm/users/server/peer_messages`. Agora sets each message's sender, so the SDK trusts every message from that user: it can end the current call. **Your token server must never give a phone a Signaling token for this user.** The SDK can't check that. Without it, the SDK hears only phones.

An invitation rings only while its `expires_at` is at most a minute past and at most two minutes ahead, by the phone's own clock. So a phone whose clock is a minute wrong still rings. A ring push has the same minute. One further off ignores the invitation and reports a non-fatal (`invitation_out_of_time`).

Agora's six timeouts come from the connect data's `settings`, the same for every provider. `settings` also holds `call_step_timeout_millis` and `call_step_mode`, for the accept check (see [The backend contract](backend-contract.md#checking-the-accept-with-your-backend)). Defaults are 30 s for ringing and recovery, 10 s for peer disconnect detection, 15 s for provider sign-in, 20 s for audio startup, and 10 s for credential requests. The clock allowance is an internal one minute. Signaling has no reconnect setting: Agora reconnects by itself, and when it gives up the SDK connects again (see [Receiving calls](receiving-calls.md#receiving-calls)).

**Call data** (`provider_data` in the call data):

```json
{ "peer_id": 1002, "channel_name": "call-channel", "rtc_token": "<optional audio token>" }
```

**Push data** (`CallPush.providerData`, see [Waking the app with a push](receiving-calls.md#waking-the-app-with-a-push)): the caller's user ID and the call's channel, as in the caller's call data, and optionally the callee's audio token for that channel.

```json
{ "caller_id": 1001, "channel_name": "call-channel", "rtc_token": "<optional audio token for the callee>" }
```

With `rtc_token`, answering joins the audio with it at once; it counts for the call whether the push or the caller's invitation rang first, and is ignored once the call was answered. Without it, the callee's app asks for the audio token after the user answers, which adds one request before the audio starts. The trade-off: a token in the push is made for every ring, most of which are never answered, and goes through FCM or APNs. A wrong or expired one fails the call with `CREDENTIAL_FAILURE`, as a wrong `rtc_token` in call data does.

A call never logs in by itself; it uses the existing connection. Agora validates channels and tokens; the SDK does not repeat those rules.

**User IDs are numbers:** `user_id`, `peer_id` and `caller_id` are JSON numbers, such as `1001`: Agora's user number, up to 4294967295. Audio joins with that number (Agora's `uid`), and Signaling uses it as text (`"1001"`). So Agora's server side, which knows users only by number, names them by your own ID: the webhook's `uid`, the kick API and the channel user list. Make the audio token for that number (Agora's `buildTokenWithUid`). A value that isn't such a number, such as `"asha"`, is invalid connect or call data, and a ring push with one is ignored. Agora checks its own rules for the number, such as not using 0. The SDK's token requests send `user_id` as a number too, and an incoming call's `providerData` has `peer_id` as a number.

**Tokens.** An audio token belongs to one call's channel, so connecting doesn't take one. For a call's audio, Agora uses the call's own `rtc_token`, else asks the host. With neither, the call fails with `CREDENTIAL_FAILURE`; so an app that receives calls must answer `media` requests. A token that is wrong or expires during the call also fails it with `CREDENTIAL_FAILURE`. When a token is about to expire, Agora asks the host for a new one. If that fails, it's only logged: the connection or call works until the token really expires, and then fails as above. A request (the `data` of `CredentialRequest.toJson()`) lists the tokens it needs in `tokens`, one item each, so one request can bring both. Joining a call's audio without the call's own `rtc_token` asks for the audio token and a fresh Signaling token. During a call's audio, a token about to expire renews both. Otherwise it asks for Signaling alone. Answer every item; a token the answer lacks fails only its own step. The backend answers with one key per item, `rtm_token` for `signaling` and `rtc_token` for `media`; other keys are ignored:

```json
{ "user_id": 1001, "tokens": [ { "scope": "signaling" }, { "scope": "media", "channel_name": "call-channel", "call_id": "<business call ID>" } ] }
{ "user_id": 1001, "tokens": [ { "scope": "signaling" } ] }
```

```json
{ "rtm_token": "<Signaling token>", "rtc_token": "<audio token>" }
```

**Mute and speaker before the audio starts.** Both commands work from ringing on: while the other phone rings (`OUTGOING`), while this one rings (`INCOMING`), and while connecting. Until this phone joins the audio, the choice is kept and applied on joining. If the engine refuses it then, the state goes back to what the engine really does.

**Dropped signaling.** Signaling (call messages) and audio use separate Agora connections. When the signaling link drops, Agora reconnects it by itself. Meanwhile the connection shows `RECONNECTING`, a call in progress keeps going on its audio, and a new call waits for the connection (up to 15 s). Agora keeps retrying by default; the connection fails only when Agora reports that it stopped trying, with `CONNECTION_LOST` unless Agora gives a more exact reason. While signaling is down, call messages wait: the SDK sends them once the link is back. The other side still learns of a hang-up from the audio.

**Signaling that fails for good during a call** (a token that can't be renewed, or the same user signing in on another device) doesn't end the call: its audio has its own connection. The connection shows `RECONNECTING` meanwhile, and closes with the error, such as `CREDENTIAL_FAILURE` or `SIGNED_IN_ELSEWHERE`, when the call ends. Until then no call messages get through, so the other phone sees a hangup when this phone leaves the audio, and a hangup there ends this call the same way, with reason `UNKNOWN`. Before a call is up, such a failure still ends it.

**Dropped audio.** When a phone loses its connection during a call, both phones wait for it to come back, for 30 seconds by default (the setting `call_reconnect_timeout_millis`), counted from the drop.
- **The phone that dropped** shows `RECONNECTING` at once. Agora keeps retrying by itself; its "connection lost" warning after 10 seconds doesn't end the call.
- **The other phone** shows `RECONNECTING` with `peer` as `RECONNECTING` once Agora reports the peer dropped: after the configured `disconnect_detection_timeout_millis` interval (10 seconds by default), subject to native detection timing. Agora receives this through its private `rtc.peer.offline_period` parameter.
- **If the connection comes back in time,** Agora rejoins the call by itself and both phones return to `IN_CALL`. Duration keeps counting meanwhile.
- **If not,** both calls fail `CONNECTION_LOST` at about the same time: "Audio connection lost." on the phone that dropped, "The other phone lost its connection." on the other.
- **If the phone that dropped comes back later,** for example after the OS froze the app, the other phone has already ended the call, and its END couldn't reach it. So a phone back after a drop asks the other phone whether the call goes on (a `check` message). A phone that has ended the call answers with its END again, and the call ends at once with that reason (`UNKNOWN` after a lost connection). Without that answer, from a phone with an older SDK or one that is offline, the call ends as before, `CONNECTION_LOST` after the wait.

When a token is about to expire, Agora asks the host for a new one and renews it in place. A failed renewal is only logged, and the call continues. If the token then expires, Agora drops the connection, and it fails with `CREDENTIAL_FAILURE`, which tells the app to connect again.

**CallKit on iOS.** While CallKit shows a call, CallKit owns the phone's audio session. The provider then sets the session itself (play and record, voice chat, both kinds of Bluetooth) and keeps Agora's engine from changing it. Without that, a swap back from a mobile call ended the mobile call, and CallKit's Speaker button lagged a tap behind the sound.

One case still fails. After the user swaps back from a mobile call that stays on hold, the Agora call has no sound until the mobile call ends. iOS interrupts the audio there and never ends the interruption, Agora's engine stops for it, and iOS lets nothing start it again. When the mobile call ends, the call gets its sound back within about two seconds: if iOS doesn't resume the call by itself, the SDK has CallKit hold and resume it. Each time a call stays held for its microphone alone for eight seconds, `microphone_hold_stuck` is reported, with Agora's reason code and whether another call came first.

**Incoming calls.** Any user logged in to the same Agora App ID can ring a connected user. Answers and hang-ups are accepted only from that call's own peer. Look the call up on your backend with `context.callId` to learn who is calling. Incoming `call.providerData` contains `call_id`, `peer_id` and `channel_name`, and never credentials. An invitation without a call ID is ignored and logged, because it could not be answered or looked up. A push from your backend reaches a callee whose app isn't running (see [Waking the app with a push](receiving-calls.md#waking-the-app-with-a-push)). iOS presents incoming calls through CallKit; Android uses incoming-call notifications and native full-screen alerts. The SDK asks for microphone permission itself when the user answers (see [Permissions](integrating-the-sdk.md#permissions)).

**Messages between devices.** Agora supplies the sender and delivers each message only to its recipient. Every message carries the `call_id`, which is how the two phones agree on which call they mean; Agora keeps no separate reference of its own. The invitation also carries the caller's `metadata`, the call's `call_type`, and the caller's `title` and `image_url`; later messages do not. Agora limits each message to [32 KB](https://docs.agora.io/en/realtime-media/rtm/build/work-with-channels/user-channel/ios). Our own fields take a few hundred bytes, so `metadata` under 16 KB always fits. An invitation over the limit is refused by Agora (error `-11010`), and the call fails with `PROVIDER_FAILURE`, carrying that code. **Message versions.** Every message carries a version, today `1`, and the SDK ignores (and reports) any version it can't read. Every later message of a call uses the version its invitation came in, because the caller can surely read its own. When a breaking format change is needed, the build that adds version 2 will also read 1 and let the backend choose which to send, switching per user once enough users have updated.

**Call numbers** (`CallSummary.quality` and `providerStats`, see [A summary of each call](calls.md#a-summary-of-each-call)). Agora reports about every two seconds, so a call shorter than that has few of them.

- Talk time: Agora says whether this phone's user is speaking. For the other person it only gives a volume, so they count as speaking above a fixed volume. Background noise can count too, so `remoteTalkMillis` and `remoteSpeaking` are estimates on Agora, and usually run higher than what the other phone counts for its own user. For how long a person spoke, read `localTalkMillis` from that person's own phone. Both are counted in steps of 200 ms. The quality's `notes` hold `REMOTE_TALK_BY_VOLUME` on every Agora call.
- `roundTripMillis` is the delay from this phone to Agora's server, not a round trip to the other phone. A report in which Agora had no delay to give, as while reconnecting, is left out. While that lasts, the live numbers and the timeline's samples have no delay. The summary keeps the last one measured as `latest`.
- Loss is what Agora measures between this phone and its server, before it repairs anything. It isn't sampled while no sound flows that way: sending while this phone is muted or on hold, receiving while it is on hold.
- `worstNetworkQuality` and `networkQuality`: Agora's grade 1 is `EXCELLENT`, 2 is `GOOD`, and 3 to 6 are `POOR`.
- `localSpeaking` and `remoteSpeaking` say whether each person spoke in the two seconds or so since Agora's report before the last.

`providerStats` has these keys, each only when Agora reported it:

| Key | Meaning |
|---|---|
| `agora_call_id` | Agora's own ID for the call, which its console and its support know it by. |
| `mos_average`, `mos_worst` | Agora's score for the other person's sound, from 1 to 5. Above 4 is excellent; below 3 is poor. |
| `frozen_millis` | How long the other person's sound was frozen, in all. |
| `end_to_end_delay_millis` | The average time from the other person's microphone to this phone's speaker. |
| `audio_loss_percent` | The average loss of the other person's sound as heard, after Agora's repairs. |
| `jitter_buffer_delay_millis` | The average delay Agora added to smooth the sound. |
| `worst_network_grade` | Agora's worst grade for this phone's network, from 1 (excellent) to 6 (down). |
| `frozen_percent` | The share of the time the other person's sound was stuck, as Agora's last report gave it. Agora counts afresh when the other phone rejoins. |
| `concealment_events` | How many times Agora made up sound for the other person's lost sound. |
| `poor_sound_reasons` | Why Agora found the other person's sound poor at any time: `their_network`, `own_network`, `weak_signal`, `wifi_and_bluetooth`. |
| `network_delay_millis` | The average delay of the other person's sound on the network alone. |
| `network_type` | The phone's kind of network at the end: `lan`, `wifi`, `2g`, `3g`, `4g` or `5g`. On iOS the kind of mobile network comes from the phone, because Agora calls a 5G network 3G there. |
| `network_changes` | How many times the kind of network changed during the call. |
| `gateway_round_trip_millis` | The average round trip to the phone's own router. |
| `cpu_app_percent`, `cpu_app_percent_worst` | How much of the phone's processor the app used, on average and at most. |
| `cpu_total_percent`, `cpu_total_percent_worst` | How busy the phone's processor was in all, on average and at most. |
| `memory_app_percent` | The average share of the phone's memory the app used. |
| `memory_app_megabytes`, `memory_app_megabytes_worst` | How much memory the app used, on average and at most. |
| `memory_total_percent` | How full the phone's memory was in all, on average. |
| `send_codec` | Agora's own number for the codec this phone sent its sound with. |
| `send_sample_rate` | The sample rate of the sound this phone sent, in hertz. |
| `audio_device_delay_millis` | The average delay in this phone's own microphone and speaker. |
| `first_audio_millis` | How long after joining the call this phone first played the other person's sound. |
