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

`LokalCallingSdk.currentCall` is `StateFlow<CallHandle?>`: null before the first call, then the latest handle, retained after completion. An outgoing call shows there from `PREPARING` on, unless another call is active. A refused second attempt emits its own failure without replacing the active handle. Every call carries its own `callId`; core never reuses a previous call's ID.

Normal outcomes use `Ended(reason)` and `CallEnded`; technical failures use `Failed(error)` and `CallFailed`. Ringing expiry is `NO_ANSWER`; media or credential deadlines are `TIMEOUT` failures. The call data's `push_wakes_callee` is true by default: your backend's push wakes the other phone, so a call to someone who can't be reached yet keeps ringing, and ends `NO_ANSWER` if nobody answers. With `push_wakes_callee` false, a call to someone whose app is offline ends `UNREACHABLE` straight away. If their app is suspended instead, Agora may not know they're gone, and it gives up delivering the invitation after a while (about 13 seconds in our tests). While this phone is connected, that also ends the call `UNREACHABLE`. If this phone is reconnecting at that moment, the timeout is this phone's problem, and the call fails with `PROVIDER_FAILURE`, whatever `push_wakes_callee` says. Providers use `UNKNOWN` when a cause cannot be established; a peer leaving does not prove an intentional hangup. When the Agora peer leaves the audio, the call waits 2 seconds for their END message, so a normal hang-up still ends as `REMOTE_HANGUP`. Duration stops at the moment they left. If their audio comes back within the wait, the call goes on and its duration counts again, the short gap included.

`DISPOSED` only describes this phone: its app called `shutdown()`. When the other phone does that, this side sees `REMOTE_HANGUP`.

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
