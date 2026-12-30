# Calls

Making a call, following its state, and what can go wrong.

## Calls and events

No CoroutineScope or public session is passed. A call has one ID: `callId`, your backend's ID for it. It is required, and both phones see the same value. To tell two handles apart inside the app, compare the handles themselves; the handle object is the attempt's identity.

**Give every attempt a fresh `callId`**, including retries and call-backs. Providers use it to tell calls apart and to ignore messages for a call that already finished. A reused ID can make the second invitation disappear silently.

Collect `LokalCallingSdk.events` before invoking `call`. Its sealed `CallingEvent` types are `IncomingCall`, `OutgoingCall`, `CallConnected`, `CallEnded` and `CallFailed`. Each exposes the call attempt’s `CallHandle` and its `CallContext`: `callId`, `Call(provider, providerData)`, `direction`, `metadata` and `callType`. An outgoing call's `providerData` is the call data's `provider_data` as sent, including any `rtc_token`.

**These lists can grow.** A later release of the same major version may add an event, a `CallEndReason`, a `CallingErrorCode`, an `AudioRoute` or a `CallType`. Give every `when` over one of them an `else` branch that does something safe.

`metadata` is a free-form `JsonObject` the caller attaches. It travels with the invitation, so the receiver sees it too, and a provider that cannot carry it leaves it null. **Nothing verifies it.** Anyone who can ring you can put anything in it, and it passes through the provider, so keep secrets out of it and never let it grant trust. Use it to fill the ringing screen at once, then confirm with your backend using `callId`. Keep it small: it rides inside the provider's invitation message, and an oversized one fails the send. **Keep the JSON under 16 KB** (its UTF-8 text, as sent), and much smaller if your backend sends ring pushes: the push carries the metadata too, and the whole push must fit FCM's 4 KB (see [Waking the app with a push](receiving-calls.md#waking-the-app-with-a-push)). That's half of Agora's limit (see [Messages between devices](agora.md#agora)). The SDK doesn't check the size. For anything bigger, send an ID in `metadata` and let the receiver fetch the rest from your backend.

`OutgoingCall` means the call request was sent to the other side, which may be ringing now; delivery is not confirmed. `CallConnected` means the media session connected, not guaranteed audible audio. Exactly one terminal outcome (`CallEnded` or `CallFailed`) is emitted per attempt. Events are transient notifications, not durable history. `LokalCallingSdk.currentCall` retains the latest handle so recreated screens can recover an incoming call without replaying an event.

Call-specific commands belong to the returned handle. Incoming events expose a handle; recreated screens recover that same handle from `currentCall`:

```kotlin
val call = LokalCallingSdk.currentCall.value ?: return
if ((call.state.value.status as? CallStatus.Ongoing)?.phase == CallPhase.INCOMING) {
    call.accept()
    // Or: call.reject()
}
call.microphone.setMuted(true)
call.microphone.toggle()
call.audio.select(AudioRoute.SPEAKER)
call.hangup()
LokalCallingSdk.disconnect(CallingProvider.AGORA)
LokalCallingSdk.shutdown() // non-suspending cleanup request; registration is retained
```

`call.state` holds everything about the call right now. Commands are grouped by device: `call.microphone` and `call.audio`. Every provider supports these, so they are never null. They work from ringing on, outgoing or incoming; only `PREPARING` refuses them, with `INVALID_STATE`, because the provider doesn't have the call yet. A choice made before the audio starts applies once it does. Optional features (video, for example) will be a nullable command object plus a nullable field in `CallState`: null means this call's provider does not support it. They arrive with a default of null, so app test fakes of `CallHandle` keep compiling.

Toggles and explicit setters share one command lock per handle. Each toggle reads the provider's latest setting when it runs, so overlapping taps do not all invert the same old value. The handle's state follows the provider's state, so right after a command returns it may still show the old value for a moment.

`CommandResult.Accepted` acknowledges a command; `CommandResult.Rejected` carries a `CallingError`. Returning a handle means an attempt was created, not that it connected. Observe state and events for the outcome. A handle can be hung up before the provider receives it; it then ends as `CANCELLED`. Expected microphone and audio route control errors return `Rejected` with the native error code and keep the call and its previous setting.

## Call state

Each handle's `state` is a `StateFlow<CallState>` with `status`, `microphoneMuted`, `audioRoute`, `audioDevices`, `connectedAtMillis`, `peer`, `onHold` and `systemIncomingCallVisible`. It changes only when something happens, never on a timer.

- **`connectedAtMillis`** is when the call first reached `IN_CALL`, in epoch milliseconds, and null before. A reconnect doesn't change it. Run your own one-second timer from it for the call's clock. `CallEnded` and `CallFailed` carry the final `durationSeconds`, which leaves out the wait after the other phone's audio left.
- **`peer`** is one `PeerStatus` for the other phone: `NONE`, `RINGING`, `RECONNECTING` or `ON_HOLD`. For a call this phone made, it's `RINGING` from when the other phone says it is ringing until it answers, so the app can show "Ringing…" instead of "Calling…". The other phone says so only after it passed its busy checks; an older app never does, so it stays `NONE`. `RECONNECTING` wins over `ON_HOLD`; a held phone that comes back shows `ON_HOLD` again.

Its `status` is sealed: `Idle`, `Ongoing(phase)`, `Ended(reason)` or `Failed(error)`. Identity and commands belong to `CallHandle`, outside the snapshot.

```kotlin
callHandle.state.collect { state ->
    when (val status = state.status) {
        CallStatus.Idle -> Unit
        is CallStatus.Ongoing -> status.phase   // the host owns rendering and navigation
        is CallStatus.Ended -> status.reason
        is CallStatus.Failed -> status.error
    }
}
```

Outgoing setup is visible as `Ongoing(PREPARING)`. The other phases are `OUTGOING`, `INCOMING`, `CONNECTING`, `IN_CALL` and `RECONNECTING`; providers may skip some. `RECONNECTING` means a connection dropped, this phone's or the other phone's, and the provider is waiting for it to come back: the call returns to `IN_CALL`, or fails with `CONNECTION_LOST` when the provider gives up. `peer` tells the two apart: `RECONNECTING` when it's the other phone that dropped, so the app can say "Waiting for the other person…" rather than "Reconnecting…". Commands keep working, `connectedAtMillis` stays, and `CallConnected` is sent only the first time. Initially the microphone is unmuted and `audioRoute` is the route the call starts on; provider reports replace these defaults. `audioRoute` shows the chosen route until the audio plays, then where the phone really plays it. Both keep their last reported settings after the call ends. A later call never updates an older handle, and completed handles reject commands with `INVALID_STATE`.

Providers own call duration: whole seconds since the attempt first entered `IN_CALL`, zero if it never connected. Terminal events carry the final duration.

### A summary of each call

`LokalCallingSdk.callSummaries` sends one `CallSummary` per finished call, after the call's last event. Send it to your own analytics, to compare providers and watch call quality. It isn't replayed, so collect it at app level, from start-up. `CallSummary.toJson()` gives it as JSON text with snake_case keys, to send as it is. In React Native, `LokalCalling.addCallSummaryListener` gives that same JSON as an object, and `LokalCalling.liveCallQuality()` the call in progress's numbers. The JSON has every field, with three exceptions: `quality` has no `local_speaking` or `remote_speaking`, a sample leaves out a key with no value instead of writing null, an event keeps what it carries in a `data` object whose keys depend on its type, and numbers with a fraction are rounded to two decimals. It starts with `schema_version` (1), `sdk_version` and `platform` (`android` or `ios`); `schema_version` goes up when a key is removed or changes its meaning.

| Field | What it says |
|---|---|
| `callId`, `provider`, `direction` | Which call, the provider that carried it, and whether this phone made or received it. |
| `userId` | This phone's user in the call: their ID with that provider, from the connect data, as text. An Agora number such as `1001` is `"1001"`. Each phone sends its own summary of a call, so your backend takes the user from here. Null when the provider didn't say. |
| `timeToRingMillis` | Outgoing: from `call()` until the call was sent to the other phone. Incoming: from the call's ring push until it rang here. Null when it never rang, or when an incoming call had no push before it. |
| `timeToConnectMillis` | Outgoing: from `call()` until both phones were in the call. Incoming: from the user's answer until then. Null when it never connected. |
| `reconnectCount`, `reconnectMillis` | How many times the call showed `RECONNECTING`, and for how long in all. |
| `durationSeconds` | The provider's duration, as on the terminal event. |
| `endReason`, `error` | How it finished: one of the two is set. `error.providerCode` has the provider's own code. |
| `ringMillis` | How long the call rang, until it was answered or ended unanswered. Null when it never rang. |
| `endedIn` | The step the call was at when it finished, such as `OUTGOING` for one nobody answered. |
| `muteCount`, `mutedMillis` | How many times the microphone was muted while both phones were in the call, and for how long in all. |
| `holdCount`, `heldMillis` | How many times the call was on hold, as when a phone call comes in, and for how long in all. |
| `audioRoute`, `audioRouteChanges` | Where the sound played when the call ended, and how many times it moved while both phones were in the call. |
| `longestReconnectMillis` | The longest single time in `RECONNECTING`. |
| `fromPush` | Whether a ring push came before an incoming call. |
| `startedAtEpochMillis`, `endedAtEpochMillis` | When the call started and finished, by the phone's own clock, to match your backend's logs. |
| `quality` | What the provider measured: see below. Null when it measured nothing. |
| `providerStats` | The provider's own numbers, as JSON. The provider's guide lists the keys. Null when there are none. |

`quality` is a `CallQuality`. Every provider fills the same fields, each from its own numbers, so compare them across providers only roughly. A field is null when the provider couldn't measure it.

| Field | Meaning |
|---|---|
| `localTalkMillis`, `remoteTalkMillis` | How long this phone's user spoke, and the other person. This user's speech isn't counted while muted or on hold. The other person's time is an estimate on some providers: the provider's guide says. For analytics, take each person's time from their own phone. |
| `remoteAudioReceived` | Whether any sound from the other person arrived. False on a call that connected means this phone heard nothing. |
| `uplinkLossPercent`, `downlinkLossPercent` | Sound lost on the way, sent and received: the `average`, the `worst` and the `latest` value. |
| `roundTripMillis` | The network delay: `average`, `worst` and `latest`. The provider's guide says what it measures. |
| `sendKbps`, `receiveKbps` | The average bitrate of the sound, each way. |
| `bytesSent`, `bytesReceived` | Bytes of sound, each way. |
| `worstNetworkQuality` | The worst grade the provider gave this phone's network: `POOR`, `GOOD` or `EXCELLENT`. |
| `networkQuality` | The grade it gave last. |
| `localSpeaking`, `remoteSpeaking` | Whether each person is speaking now. Only during the call: null in a summary, whose JSON leaves both out. |
| `notes` | How some of these numbers were measured, as a set of `CallQualityNote`. See below. |

**Notes.** A provider can't always measure a number the way its name suggests. `notes` says so in a form code can read, so your analytics can leave a number out or read it differently:

| Note | What it means |
|---|---|
| `REMOTE_TALK_BY_VOLUME` | `remoteTalkMillis` and `remoteSpeaking` come from the other person's volume alone, so noise counts as speech. Use the other phone's own `localTalkMillis` instead: both summaries have the same call ID. |
| `SPEECH_BY_SERVER` | Who speaks is what the provider's server says, for both people. The two phones agree, but the server may count noise as speech. |
| `RECEIVE_LOSS_INCLUDES_SENDER` | `downlinkLossPercent` includes what the other phone lost on its way to the provider's server, so it isn't this phone's network alone. |
| `BYTES_UP_TO_LAST_REPORT` | `bytesSent` and `bytesReceived` stop at the provider's last report, some seconds before the call ended, so they are too low. The bitrates are right. Only in a summary. |

More notes may be added. Treat one you don't know as nothing.

Agora and Stream both fill `quality` and `providerStats`, on Android and iOS.

**Over time.** `CallSummary.timeline` holds the call as it went, for a closer look than the totals give. Every time in it is in milliseconds since the call started.

- `events`: what happened and when. The types are `RINGING`, `ANSWERED` (an incoming call, by the user), `CONNECTED`, `MUTED`, `UNMUTED`, `HELD`, `RESUMED`, `PEER_HELD`, `PEER_RESUMED`, `RECONNECTING`, `RECONNECTED` and `AUDIO_ROUTE_CHANGED`, which says where the sound moved to. `HELD` is a hold on this phone. `PEER_HELD` is one the other phone reported, as when a phone call comes in there: nothing arrives from it until `PEER_RESUMED`. The rest are the unusual moments, below. More types may be added, so skip one you don't know.
- Unusual moments are events too, for finding what went wrong and when. Each has a start and an end, and `value` holds its number:

  | Start | End | What it means | `value` |
  |---|---|---|---|
  | `HIGH_LOSS` | `LOSS_NORMAL` | Packet loss, either way, reached 10%. It ends under 5%. | The loss that started it; at the end, the worst of the stretch. `direction` says which way that loss was: `UPLINK`, in what this phone sent, or `DOWNLINK`, in what it received. |
  | `HIGH_DELAY` | `DELAY_NORMAL` | The round trip reached 400 ms. It ends under 300 ms. | The delay that started it; at the end, the worst of the stretch. |
  | `POOR_NETWORK` | `NETWORK_RECOVERED` | The provider graded this phone's network as poor. | None. |
  | `NO_AUDIO_ARRIVING` | `AUDIO_ARRIVING` | Nothing arrived from the other person, while connected and not on hold, here or on the other phone. | None. |
  | `SLOW_CONNECT` | | The call took five seconds or more to connect after it was answered. | That time, in milliseconds. |

  In the JSON, an event is `at_millis`, `type` and, for a type that carries something, a `data` object:

  | Type | `data` |
  |---|---|
  | `AUDIO_ROUTE_CHANGED` | `audio_route` |
  | `HIGH_LOSS` | `percent`, `direction` |
  | `LOSS_NORMAL` | `worst_percent`, `direction` |
  | `HIGH_DELAY` | `millis` |
  | `DELAY_NORMAL` | `worst_millis` |
  | `SLOW_CONNECT` | `millis` |

  They come from the provider's reports, so each is as late as those are: about two seconds on Agora, up to ten on Stream on Android. A stretch still going on when the call ends has no end event. A call has at most 200 of them.
- `samples`: the call at one moment each, from when the two phones were in it: the network grade, the delay, the loss each way, the bitrate each way and who was speaking. These are the values at that moment, not averages. A field is null when the provider hadn't measured it.
- `sampleIntervalMillis`: the shortest time between two samples. It is five seconds. A call so long that it fills the list (720 samples, an hour) keeps every other sample and doubles the interval, so the summary stays a fair size. The events stop at 500.

A gap between two samples doesn't by itself say the provider stopped reporting: samples are at least `sampleIntervalMillis` apart, and a long call is thinned. A gap much longer than that is a stretch the provider reported nothing in, as while the call was reconnecting. The `RECONNECTING` events say so directly. `receiveKbps` at zero means nothing arrived from the other person.

**During the call,** `LokalCallingSdk.liveCallQuality` holds the same `CallQuality`, measured so far. For what is happening now, read each measure's `latest`, `networkQuality`, `localSpeaking` and `remoteSpeaking`. The SDK keeps no history: to draw a graph, keep the values you collect. It is null with no call, and until the provider measured something. Agora renews it about every two seconds. Stream renews it whenever it reports something: speech starting or stopping, a new network grade, or a stats report.

```kotlin
LokalCallingSdk.liveCallQuality.collect { quality ->
    // Show quality?.roundTripMillis, quality?.downlinkLossPercent and so on.
}
```

`LokalCallingSdk.liveProviderStats` holds the provider's own numbers the same way: what `providerStats` will end with, so far, as a `JsonObject`. It is null with no call, and for a provider that has none. `liveProviderStatsJson` holds the same as JSON text, which is what Swift code should read.

Lengths of time are measured on this phone, on a clock that never jumps. The two epoch times use the phone's own clock, which the user can change. A call turned away before it rang, as busy, has no summary.

**Sending them to your backend.** `callSummaries` isn't replayed, so a summary made with no network, or for a call that woke a closed app, is easy to lose. `LokalCallingSdk.setCallSummaryUploader` takes that over: the SDK keeps each summary and gives it to your uploader until your backend has it. Your uploader only makes the request.

```kotlin
LokalCallingSdk.setCallSummaryUploader { summaryJson ->
    when (api.postCallSummary(summaryJson).code) {      // your own API call, on your own thread
        in 200..299 -> CallSummaryUpload.SENT
        400, 422 -> CallSummaryUpload.GIVE_UP           // refused for good: no later try would work
        else -> CallSummaryUpload.TRY_LATER
    }
}
```

- Set it at startup, in your Application class on Android, beside the credential provider.
- The SDK hands over what waits when you set it, after each call and after `connect()`. Oldest first, up to ten at once. No run starts while a call is in progress, though one that was running goes on, and a logout's last run happens even then.
- After a `TRY_LATER`, or an uploader that throws, the run starts no further upload: the rest wait for the next one.
- A summary is dropped when it has waited seven days or been tried fifteen times, and the oldest go when more than fifty wait.
- The summary your uploader gets has at most `settings.call_summary_max_samples` of the call's `timeline.samples`, thinned evenly when the call has more. That is 0 unless your backend's connect data sets it, and `timeline.samples_included` is then false. The events stay either way, and `callSummaries` always has the samples.
- The same summary can come twice, as when the app stops right after sending it. Keep one per call and user on your backend.
- Take the user from the summary's `user_id`, never from who is signed in when it arrives: a summary can wait through a sign-out and be sent by the next user's session. Your backend knows who was in each call, so it can refuse a summary whose user wasn't.
- At a logout, the SDK makes one last upload run, of five seconds at most, and then removes what waits, tried or not. With many waiting, the run can end before some are handed to the uploader. A logout is `disconnect` of the only provider the user is on, or `shutdown()`. Disconnecting one of two providers isn't one. With no user connected, as right after the app starts, neither is a logout: what waits stays for the next connect. `disconnect` returns when that run is over, so sign your own session out after it returns.
- A lost summary is reported to your crash reporter as a non-fatal, `call_summary_lost`, with its `reason`: `too_old`, `too_many_tries`, `over_cap`, `broken`, `not_saved`, `gave_up` or `logout`. One report covers every summary lost for that reason at that moment, with their `count`. A `TRY_LATER` is not reported.
- `setCallSummaryUploader(null)` stops keeping summaries and removes the stored ones.

`LokalCallingSdk.currentCall` is `StateFlow<CallHandle?>`: null before the first call, then the latest handle, retained after completion. An outgoing call shows there from `PREPARING` on, unless another call is active. A refused second attempt emits its own failure without replacing the active handle. Every call carries its own `callId`; core never reuses a previous call's ID.

Normal outcomes use `Ended(reason)` and `CallEnded`; technical failures use `Failed(error)` and `CallFailed`. Ringing expiry is `NO_ANSWER`; media or credential deadlines are `TIMEOUT` failures. The call data's `push_wakes_callee` is true by default: your backend's push wakes the other phone, so a call to someone who can't be reached yet keeps ringing, and ends `NO_ANSWER` if nobody answers. With `push_wakes_callee` false, a call to someone whose app is offline ends `UNREACHABLE` straight away. If their app is suspended instead, Agora may not know they're gone, and it gives up delivering the invitation after a while (about 13 seconds in our tests). While this phone is connected, that also ends the call `UNREACHABLE`. If this phone is reconnecting at that moment, the timeout is this phone's problem, and the call fails with `PROVIDER_FAILURE`, whatever `push_wakes_callee` says. Providers use `UNKNOWN` when a cause cannot be established; a peer leaving does not prove an intentional hangup. When the Agora peer leaves the audio, the call waits 2 seconds for their END message, so a normal hang-up still ends as `REMOTE_HANGUP`. Duration stops at the moment they left. If their audio comes back within the wait, the call goes on and its duration counts again, the short gap included.

`DISPOSED` only describes this phone: its app called `shutdown()`. When the other phone does that, this side sees `REMOTE_HANGUP`.

## Calls in CallKit on iOS

On an iPhone, a call is one of the phone's own calls, shown by CallKit:

- **Which calls:** every outgoing call, from the moment the provider takes it, and an incoming call answered on CallKit's screen. An incoming call answered in your app leaves CallKit. The simulator has no CallKit, so no call is shown there.
- **What the user gets:** the call on the lock screen and in the green bar, with End, Mute and Speaker. Your app still shows its own call screen. If CallKit refuses a call, the call goes on without it and `callkit_start_failed` is reported.
- **Mute goes both ways.** A mute in your app shows on CallKit's button. CallKit's button mutes the call when your app isn't in front; while it is in front, your app's own button decides.
- **Another call holds it.** When a mobile call rings, iOS offers "Hold & Accept", and the call goes on hold as described in [Receiving calls](receiving-calls.md#background). It resumes when the other call ends. The user can also swap between the two calls on iOS's screen.
- **The side button ends a call on the earpiece.** iOS does this for every call, a mobile call too, and an app can't change it. On the speaker or a headset the button only locks the screen.

One case has no sound, on Agora and on Stream: after a swap back from a mobile call that is still on hold, the call is silent. iOS interrupts the app's audio there and doesn't end the interruption. The sound comes back when the mobile call ends on the iPhone. When the other person ends the mobile call, iOS says nothing: an Agora call still gets its sound back within about two seconds, because the SDK has CallKit hold and resume it, and a Stream call stays silent until it ends. [The Agora guide](agora.md) has how an Agora call reports it.

## Calls in Telecom on Android

On Android 8 and newer, the SDK registers each call with Android's Telecom, so the phone knows of it:

- **Which calls:** every outgoing call, from the moment the provider takes it, and every incoming call, from the moment it rings. Android 7 has no such calls, and works as before.
- **What the user gets:** a headset, a watch or a car can answer and end the call. Your app still shows its own screens, and the SDK's call notification and ringtone are unchanged.
- **A mobile call holds it.** When the user answers a mobile call, Android holds the call at once, as described in [Receiving calls](receiving-calls.md#background). It resumes when the mobile call ends.
- **Android owns the audio route.** While Telecom has a call, `state.audioRoute` and `state.audioDevices` come from Android, and `call.audio.select(route)` asks Android for the route. Your app's code doesn't change. A call that starts on the speaker still does, unless a headset has the sound.
- **Mute.** A mute from a headset, a watch or a car mutes the call and shows in `state.microphoneMuted`. Android can't be told of a mute made in your app, so a car's screen may still show the call as unmuted.

If Telecom refuses a call, the call goes on without it and `telecom_add_failed` is reported. Your backend can turn Telecom off for everyone with `android_telecom_enabled` (see [the settings](integrating-the-sdk.md#how-the-app-uses-the-sdk)).

Not checked yet: a Bluetooth headset's own buttons.

## Speaker or earpiece

Calls start on the earpiece, like a phone call. To start them on the speaker instead, set `configure { startOnSpeaker = true }`, for example at startup. It's saved, like every option.

It applies to outgoing and incoming calls that start after you set it. A call's `state.audioRoute` shows it from the start. The user can still switch during a call with `call.audio`.

## Where the sound plays

During a call, `state.audioDevices` lists where the sound can play, for example the earpiece, the speaker and "OnePlus Buds 3". `state.audioRoute` is where it plays: from ringing on, the route the call starts on; right after `call.audio.select(route)`, the new choice; once the audio plays, where the phone really plays it, for example `BLUETOOTH` when earbuds take the sound. Show the control a phone call shows:

- **Two choices** (the earpiece and the speaker): a speaker on/off button, on when `audioRoute` is `SPEAKER`.
- **More,** for example earbuds too: a list of `audioDevices`, with `audioRoute` ticked.

```kotlin
val state = call.state.value
if (state.audioDevices.size > 2) {
    AudioPicker(state.audioDevices, selected = state.audioRoute, onPick = { scope.launch { call.audio.select(it) } })
} else {
    val onSpeaker = state.audioRoute == AudioRoute.SPEAKER
    // Null on a device with no earpiece and nothing plugged in: the speaker is the only choice.
    val off = state.audioDevices.firstOrNull { it.route != AudioRoute.SPEAKER }?.route
    SpeakerButton(on = onSpeaker, enabled = off != null, onTap = {
        scope.launch { call.audio.select(if (onSpeaker && off != null) off else AudioRoute.SPEAKER) }
    })
}
```

- The list is never empty during a call. The phone's devices are listed from ringing on; until then (and always on iOS, for now), it's the earpiece and the speaker.
- Picking the route already chosen changes nothing, so a quick second tap is harmless.
- A headset that connects during a call takes the sound. When it leaves, the sound goes back to the speaker if that was chosen, else to another connected headset, or the earpiece.
- **Android:** a wired or USB headset hides the earpiece, as on a phone call: Android won't play a call there while one is connected, though some phones still list it. So the list is the speaker and the headset, and `select(EARPIECE)` is refused. When the headset leaves, the earpiece is back. Bluetooth earbuds don't hide it.
- **iOS, for now:** the list is always the earpiece and the speaker. Picking the earpiece turns the speaker off, and iOS itself uses a connected headset.

## Errors

`CommandResult.Accepted` is an acknowledgement singleton. `CallingError` keeps a common `code`, an explanatory `message` and an opaque `providerCode`. Native failures keep their numeric codes where available. Credential problems use `CREDENTIAL_FAILURE`; they never claim a token expired. Deadlines use `TIMEOUT`.
