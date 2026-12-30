# The Stream provider

What the Stream provider needs from the backend. This guide covers the ring time only. The provider's data is not final yet, so it is not described here.

## Ring time

**Set the call type's ring times in Stream above the SDK's own.** In Stream's dashboard, on the call type your calls use, set both ring times to more than the SDK's call step timeout, its ring timeout and its audio connection timeout together:

| Stream's setting | Must be more than |
|---|---|
| `auto_cancel_timeout_ms` | `call_step_timeout_millis` + `incoming_call_ring_timeout_millis` + `call_media_connection_timeout_millis` |
| `incoming_call_timeout_ms` | the same |

With the SDK's defaults that is more than 60 s (10 s + 30 s + 20 s). 70 s is a good value. Stream's own default is 15 s, which is too short. The call step timeout is in the sum because Stream can start ringing before the caller's request to ring comes back, and the SDK's ring timer starts only then. The three SDK settings come from the connect data's `settings`: see [Integrating the SDK](integrating-the-sdk.md).

**Why.** Two timers watch a ringing call. The SDK has its own, from the connect data, the same for every provider. Stream's SDK has another, from the call type. Stream's timer treats a call as still ringing until the caller's audio has joined, and it leaves the call when its time runs out, even in the middle of joining. So a call answered shortly before Stream's time ends is dropped. With Stream's time above the SDK's, the SDK's timers always end the call first and Stream's timer never fires.

**What a too-short ring time looks like.** With Stream's 15 s:

- An unanswered call ends with `NO_ANSWER` after 15 s, not after the SDK's ring timeout.
- A call answered about 12 to 14 s into the ring fails on the caller with `PROVIDER_FAILURE`. On Android the message says "Stream could not join the call" and gives Stream's ring state and ring time.
- A call answered just before 15 s connects, then ends on both phones a second later with `REMOTE_HANGUP`.
- A call answered at 15 s leaves the caller in `CONNECTING` until `call_media_connection_timeout_millis`, then fails with `TIMEOUT`.

**Android and iOS differ.** An Android caller sends the ring time with each call it creates, so its calls are right even when the dashboard is not. An iPhone caller can't: Stream's iOS SDK takes no ring time when it creates a call, and setting it afterwards would delay every ring by about a second. So calls from an iPhone follow the dashboard alone.

**If you change the SDK's timeouts,** check the dashboard value again. Raising `call_step_timeout_millis`, `incoming_call_ring_timeout_millis` or `call_media_connection_timeout_millis` past Stream's ring times brings the dropped calls back for iPhone callers.

## When a call is connected

On Android a Stream call shows `IN_CALL` once its sound flows both ways: this phone sends its microphone, or is muted, and the other phone sends its own. Two phones that have only joined can't hear each other yet. The wait for the sound is at most three seconds, since a phone that joins muted sends none. On iOS a call shows `IN_CALL` when both phones have joined.

## Joining while the call rings

Joining a call's audio takes Stream's Android SDK about three seconds. Your backend can have the caller's audio join while the other phone still rings, with the microphone off. When that phone answers, only the microphone is left to start, and the two hear each other sooner.

Turn it on with `"join_while_ringing": true` in Stream's `provider_data` of the connect data, as in [Messages from your backend](#messages-from-your-backend). It is off when left out, and the caller's audio then joins once the call is answered.

- The caller can't be heard and hears nothing while the call rings.
- A ring that ends unanswered leaves the audio: cancelled, declined, busy, not answered or ended by your backend.
- Stream counts the caller as a participant from the ring on. Its `call.session_started` and `call.session_participant_joined` events come when the call rings, not when it is answered. Take the answer from `call.accepted`.
- It applies on Android. On iOS the caller's audio joins once the call is answered, whatever the setting.

## Dropped connections

**The phone that dropped** shows `RECONNECTING` at once. Stream gets the audio back by itself, and the call returns to `IN_CALL`. If it stays away for `call_reconnect_timeout_millis` (30 seconds by default), the call fails with `CONNECTION_LOST`, "Audio connection lost." Stream's own SDK gives up after 30 seconds too, so a longer setting has no effect.

**The other phone** learns of a drop late. Stream tells it nothing while it waits for the dropped phone, which takes about 40 seconds. Until then the call stays `IN_CALL` with no sound from the other side. Then it shows `RECONNECTING` with `peer` as `RECONNECTING` for 5 seconds, and fails with `CONNECTION_LOST`, "The other phone lost its connection." This differs from Agora, where the other phone shows `RECONNECTING` after about 10 seconds.

**A phone that comes back** after a short drop may join the call again. The other phone then shows `RECONNECTING` for a moment and returns to `IN_CALL`.

**Stream's login is a second connection.** The call's audio can go on without it, but the other phone's hang-up, its hold and your backend's end all arrive over the login. So a connected call also shows `RECONNECTING` while the login is away, and returns to `IN_CALL` when it is back. If the login stays away for `call_reconnect_timeout_millis`, the call fails: with `CREDENTIAL_FAILURE` when Stream refused the token and your app had no new one, and with `CONNECTION_LOST` otherwise.

**A login token Stream refuses at connect** is told differently on the two platforms. On iPhone the connection fails with `CREDENTIAL_FAILURE`. On Android it fails with `PROVIDER_FAILURE`, "Stream did not connect.": Stream's Android SDK drops a refused token and doesn't say why. So on Android, don't rely on the code to tell a bad token from another failure. Either way the SDK connects again by itself, with fresh data from your `ConnectRequestProvider`. A token that expires later is not affected: Stream asks your app for a new one.

**A hang-up ends the call in Stream** for both phones. That is how the other phone tells a hang-up (`REMOTE_HANGUP`) from a drop. A phone that can't reach Stream when it hangs up looks like a drop to the other phone.

## Call numbers

`CallSummary.quality` and `providerStats` (see [A summary of each call](calls.md#a-summary-of-each-call)).

- On Android the reports come about every ten seconds, so `bytesSent` and `bytesReceived` stop at the last report: up to ten seconds of the call's end are missing from them. The bitrates are right, since they are averaged up to that report. On iOS the reports come about every two seconds. A summary whose totals stop more than three seconds before the call's end has `BYTES_UP_TO_LAST_REPORT` in its quality's `notes`.
- Talk time: Stream's server says when each person is speaking. The time between "speaking" and "not speaking" is counted. The server may count noise as speech. The quality's `notes` hold `SPEECH_BY_SERVER`.
- The network numbers (loss, delay, bitrate, bytes) come from a report Stream reads every few seconds, at an interval its server sets. Stream takes its first report as the audio joins, before any sound, so a call shorter than the interval has little or none of them.
- `remoteAudioReceived` is true once sound arrived at this phone. The server hearing the other person doesn't count: that doesn't say the sound reached this phone. It is false only when a later report still says nothing arrived, and null on a call too short for one.
- `roundTripMillis` is the round trip between this phone and Stream's audio server, not to the other phone. It and the loss sending aren't sampled while this phone is muted or on hold.
- Loss sending is what Stream's server says it lost of this phone's sound. Loss receiving is what this phone lost of the sound sent to it. That includes what the other phone lost on its way to Stream's server: the server passes the sound on with those packets missing. So a phone on a good network shows loss receiving when the other phone's network is bad. The quality's `notes` hold `RECEIVE_LOSS_INCLUDES_SENDER`.
- Bitrates are the bytes of sound over the time from joining the audio until the last report.
- On Android, the report is a part of Stream's SDK that Stream marks as internal. If your app brings another version of Stream that changed it, the network numbers are left out and the call is unaffected.

`providerStats` has these keys, each only when Stream reported it:

| Key | Meaning |
|---|---|
| `session_id` | Stream's own ID for this phone's part in the call, which its dashboard knows it by. |
| `sfu` | Stream's audio server the call ran on: its address on Android, its name on iOS. |
| `jitter_millis`, `jitter_millis_worst` | How unevenly the other person's sound arrived: the average and the worst. |
| `stats_reports` | How many reports the network numbers come from. |

More of the call, from WebRTC and from what Stream tells the phone:

| Key | Meaning |
|---|---|
| `call_session_id` | Stream's own ID for the call's session, which its dashboard and its call reports know the call by. |
| `sfus`, `sfu_count` | Every audio server this phone used in the call, in order, and how many. More than one means the call moved. |
| `max_participants` | The most people in the call at once, as this phone saw it, its own user included. |
| `relayed` | Whether this phone's sound went through a relay (TURN) at any time. |
| `relay_protocol` | The protocol to that relay: `udp`, `tcp` or `tls`. |
| `network_type` | The phone's kind of network, as WebRTC names it: `wifi`, `cellular` and so on. |
| `concealed_audio_percent` | How much of the other person's sound WebRTC made up, because its packets were lost or late. |
| `concealment_events` | How many times it had to. |
| `jitter_buffer_millis` | The average delay WebRTC added to smooth the sound. |

## Messages between the phones

During a call the two phones tell each other four things, as custom events on the Stream call:

| Message | Sent when | The other phone shows |
|---|---|---|
| `ringing` | the callee's phone starts to ring | `peer = RINGING` |
| `hold` | the phone holds the call, for a phone call | `peer = ON_HOLD` |
| `resume` | the phone takes the call off hold | `peer = NONE` |
| `ended_by_server` | your backend ended the call on the phone | the call ends with `ENDED_BY_SERVER` |

A phone takes these only from the call's other user.

**Hold on Android.** Stream's microphone can only be muted: it goes on recording while a call is held. Nothing is sent, and the other phone hears nothing.

## Messages from your backend

Your backend can end a call or send your app its own messages, as in [Messages from your backend](backend-contract.md#messages-from-your-backend). With Stream it sends a custom event on the call, from a user of its own. Name that user in the connect data:

```json
{ "api_key": "made-up-api-key", "user_id": "1001", "user_token": "made-up-user-token", "server_id": "server", "join_while_ringing": true }
```

`join_while_ringing` is optional too: see [Joining while the call rings](#joining-while-the-call-rings).

`server_id` is optional. Without it, no message counts as the backend's. The user must exist on Stream: Stream refuses an event from a user it doesn't know. Create it once with Stream's server API.

The event's custom data is the message, the same one your backend sends with Agora:

```json
{ "lokal_calling": { "call_id": "call-1", "action": "end" },
  "app": { "type": "CALL_ENDED", "reason": "zero_balance" } }
```

- **`lokal_calling`**: only `end` counts, and `call_id` must be the call the event is sent on. That call ends on the phone with `ENDED_BY_SERVER`. Both phones get the event, a ringing phone too. Each phone that gets it also tells the other, and a caller withdraws its ring with the reason, so a phone that missed the event still ends with `ENDED_BY_SERVER`. Agora's other keys, such as `channel_name` and `expires_at`, may be sent and are ignored.
- **`app`** is yours. The SDK passes it on unread, as `LokalCallingSdk.backendMessages`.

Send either or both. Don't use the key `lokal`: the phones' own messages use it.

**Only during a call.** A phone gets a call's events from its ring until the call ends. A phone that is rung asks Stream for the call's events as the ring arrives, so an event sent in that first moment can miss it. Unlike Agora, there is no way to reach a phone that has no call.

## Audio devices

**Android.** A Stream call lists the phone's audio devices in `state.audioDevices`, as an Agora call does: the earpiece, the speaker, a wired headset and Bluetooth. `call.audio.select` takes any of them. Stream moves the sound by itself when a headset connects or leaves, and `state.audioRoute` follows it.

- The list comes once the call's audio has joined. Until then it is the earpiece and the speaker.
- A device has no name: Stream gives only its kind, so earbuds are listed as `BLUETOOTH` with a null `name`.
- Stream doesn't list USB audio devices.

**iOS, for now.** The list is always the earpiece and the speaker.

## Waking the app with a push

A phone that isn't connected to Stream gets no ring. Your backend's push wakes it, as [Waking the app with a push](receiving-calls.md#waking-the-app-with-a-push) describes. The app passes the push to `LokalCallingSdk.handlePush`, and Stream's own push service isn't used.

**Push data** (`CallPush.providerData`) is optional for Stream. The push's `call_id` is the Stream call's ID, and Stream has the rest: who is calling, and what the caller's phone stored on the call.

- **`stream_call_type`**: the call's Stream type, when it isn't `default`.

```json
{ "stream_call_type": "audio_call" }
```

What the SDK does with a ring push:

1. It connects to Stream, with the connect data your app gives.
2. It asks Stream for the call. That also starts the call's events for this phone.
3. It rings if the call is still ringing for this user. A call that ended, was withdrawn, or was answered or declined on another device doesn't ring.

A cancel push stops the ring with the push's reason. A ring that comes after its cancel, from a push or from Stream, doesn't ring.

A phone that is connected gets Stream's own ring too. The call rings once, whichever comes first.

## Android permissions

Stream's library is built for video too. The SDK takes out of your app what a voice call never uses:

- The permissions `CAMERA`, `FOREGROUND_SERVICE_CAMERA`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK` and `FOREGROUND_SERVICE_PHONE_CALL`.
- Stream's own call, livestream and screen-share services.

A permission your app's own manifest declares stays. One that only another library declares is taken out too. So if your app uses the camera through a library, declare `CAMERA` in your own manifest.

AndroidX Telecom's entries and `MANAGE_OWN_CALLS` stay in the app. The SDK doesn't use them, but another library may.
