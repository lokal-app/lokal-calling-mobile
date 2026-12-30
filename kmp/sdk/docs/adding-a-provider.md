# Adding a provider

For working on the SDK: the contract a provider implements, and where the code lives.

## Provider contract

Providers implement `CallingProviderHandler` and create one `ProviderCall` per attempt. The provider owns everything about its calls: setup, signaling, media, duplicate filtering, durations and outcomes. Core only routes requests, applies the one-call rule and turns each `ProviderCall` into a handle and events.

Everything a provider implements or calls carries `@CallingProviderApi`: the types here, and `LokalCallingSdk.register` and `registerUnavailable`. Using one without the opt-in is a compile error, so app code can't touch them by accident. The SDK's own modules opt in once, in `kmp/sdk/build.gradle.kts`. A provider module outside this build adds `@OptIn(CallingProviderApi::class)`. These types can change in any release, and are left out of core's `api/` files.

- `provider` and `metadata` say which provider this is and its versions, for the status report. `readiness()` says whether it can take a call now: `Ready`, or `NotReady(reasonCode, reasonMessage)`. The default is `Ready`.

- `connect(providerData, credentials, settings)` brings the user online; `settings` are the backend's calling settings, the same for every provider, and apply to calls from then on; `connection` reports login status. Called again while connected, it applies the new data, keeping the user online where it can. If a call in progress stops that, it returns `PROVIDER_BUSY`, and core calls again when the call ends.
- `startCall(callId, providerData, metadata, pushWakesCallee, callType, caller)` returns a call at once, in `PREPARING`. Any failure, including bad data, arrives as `Failed` on that call; it never throws. Core guarantees `callId` is not blank. Carry `metadata` to the other side unchanged if the provider can, and ignore it otherwise. With `pushWakesCallee`, keep ringing when the other phone can't be reached at first, rather than ending `UNREACHABLE`. Send `callType` and `caller` (the call data's `title` and `image_url`) with the invitation.
- `incomingCalls` emits each invitation once, in `INCOMING`. Its `ProviderCallContext` carries the `callId`, the `providerData`, whatever `metadata` arrived, the `callType` and the `caller`. To replace a call with an invitation, end the old call's state before emitting the invitation; core then sees the line free.
- Each `ProviderCall.state` starts `Ongoing` and ends exactly once in `Ended` or `Failed`.
- A `ProviderCall` takes the call's commands: `accept`, `reject(reason)`, `hangup`, `setMicrophoneMuted`, `selectAudioRoute` and `setOnHold`. The default `setOnHold` refuses.
- `setStartOnSpeaker(enabled)` says whether calls created from now on start on the speaker. Core calls it when the provider registers and whenever the app changes the setting. A new call's first state must already show it.
- `disconnect` and `dispose` end the provider's calls through their own state.
- `ringing()` on an incoming `ProviderCall`: core calls it once it rings the call (after its busy checks). Tell the caller if the provider can; the caller's call state then shows `peer` as `RINGING`. Agora sends a `ringing` message. The default does nothing.
- `receivePush(push)` gets a `CallPush` for one of the provider's calls, already checked by core (valid, and a ring not expired). A ring should ring the call as if its invitation had arrived, once even if the invitation arrives too; a cancel stops it ringing. The default does nothing.
- `ProviderCall.end(reason)` and `fail(error)`: core ends a call itself, as when the app's accept check says no. End it as a hang-up does, and tell the other phone `reason`, or, for a failure, what the provider tells it for other failures.
- `ProviderCall.quality` and `providerStats`, and `liveQuality` and `liveProviderStats` for the numbers so far during the call, are the finished call's numbers for its `CallSummary`: the fields every provider shares, and the provider's own as JSON. Core reads both once, after the call finished, so set them before the call's state turns `Ended` or `Failed`. The default for both is null. List the provider's own keys in its guide.
- `backendMessages` emits each message your backend sent the app through the provider, once. Core passes each on as `BackendMessage`. The default is empty.

The `:test-kit` module holds the shared contract tests (`CallingProviderContract`) and an in-memory `FakeCallingProvider`. Every provider module runs the contract against itself. A fake call ends by itself with `ended(reason)` or `failed(error)`, and accepts into `acceptsTo` (`IN_CALL` by default). The fake provider sends backend messages with `backendSends(body)`.

## Code layout

Core's public files share one package, `com.lokalapps.sdk.calling`. This map says who each one is for.

**For apps:**

- `LokalCallingSdk.kt`: public entry point.
- `CallHandle.kt`: everything about one call. `CallHandle` (state and call commands), `CallMicrophone` and `CallAudio` (device commands), `CallContext`, `CallState` with `CallStatus`, `CallPhase` and `CallEndReason`, and `Call`, the provider envelope a call carries. Apps may implement the interfaces in their own tests.
- `BackendData.kt`: what the backend sends, read by `ConnectRequest.fromJson`, `CredentialAnswer.fromJson` and `LokalCallingSdk.call` (`CallingSettings`, `ProviderConnect`, `InvalidBackendDataException`, `ThrowsInvalidBackendData`).
- `CallEvents.kt`: `CallingEvent`, `CommandResult`, `CallingError` and `CallingErrorCode`.
- `Connection.kt`: going online. `ConnectRequestProvider` (the backend's latest connect data), `ConnectResult` and `ProviderOutcome` (what `connect()` did), `ProviderConnection` and `ConnectionState` (a provider's login status), and `CredentialRequest` with the host's `CallingCredentialProvider` callback.
- `CallingProvider.kt`: the provider enum and its codes, and the status report: its available and unavailable entries, and `ProviderMetadata`.
- `CallType.kt`: what a call carries (`audio`), from the backend's `call_type`.
- `CallPush.kt`: the backend's push, which the SDK reads from the data the app passes to `handlePush`.
- `CallSteps.kt`: the accept check. `CallStepHandler`, `CallStep` and `StepAnswer`.
- `CallingOptions.kt`: the app's options, and the builder `LokalCallingSdk.configure` changes them with.
- `BackendMessage.kt`: a message from your backend, from `LokalCallingSdk.backendMessages`.
- `CallLink.kt` (Android only): the call deep link. `LokalCallingSdk.isCallLink` and `openedForCall`.

**For providers:**

- `CallingProviderHandler.kt`: the provider contract (SPI). `CallingProviderHandler` with `ProviderReadiness` and `CredentialSource`; `ProviderCall` with `ProviderCallContext`, `ProviderCallState` and `RejectReason`; and the `@CallingProviderApi` opt-in marker, which all of them carry.

**Internal:**

- `internal/runtime/CallingRuntime.kt`: routing, the one-call rule and connecting, and reading call pushes.
- `internal/runtime/RuntimeCall.kt`: the SDK's `CallHandle`. Everything about one call: follows the provider's call, mirrors its state, sends its events and forwards commands.
- `internal/runtime/ProviderRegistry.kt`: registration, metadata and readiness.
- `internal/runtime/AcceptCheck.kt`: runs the app's `CallStepHandler` alongside an accept.
- `internal/runtime/AutoConnect.kt`: the SDK's own connects: after a drop, for a ring push, and for a call.
- `internal/microphone/`, `internal/ringing/`, `internal/audio/`, `internal/phonecalls/`: the phone features, each with its Android and iOS versions.

**Agora's folders** (`providers/agora`, package `com.lokalapps.sdk.calling.agora`), by what the code is about:

- `signaling/`: Agora Signaling (RTM). The call message format (`CallProtocol`), its part of the transport, and each platform's client.
- `media/`: the call's audio (Agora RTC). Its part of the transport and each platform's audio engine. Video would go here: it shares the RTC engine and channel.
- `call/`: one call from start to end, using both. `AgoraCallingHandler` (the provider), `CallCoordinator`, the call's state and timing, and each platform's bridge joining Signaling and audio.
- `common/`: what several parts share. Connect and call data, token requests, the combined transport (`AgoraTransport`), engine release, diagnostics.
- At the top: `AgoraErrors`, metadata and each platform's registration.

**Public API.** `core` and `agora` use Kotlin's explicit API mode: every public declaration says `public`. Their public API is recorded in each module's `api/` folder, and `check` fails when the code no longer matches it. After a deliberate API change, run `./gradlew updateKotlinAbi` and review the diff with the code change. Adding a field to a public `data class` changes its constructor and `copy()`, which breaks apps built against the old version, so the diff is worth reading.

**CallKit on iOS.** Core shows calls in CallKit for every provider: it starts an outgoing call there, and passes CallKit's End, Mute and Hold to the call. A provider needs nothing for that. While CallKit shows a call it owns the audio session, so a provider whose engine manages the session asks `callKitShowsCall(callId)` (iOS only, on the main thread) and leaves the session alone while it is true. A mobile call or another app's call doesn't count.

Provider modules register one retained handler at app start: Android App Startup and iOS eager registration, as Payment gateway modules do. Registration is marked `@CallingProviderApi`, like the rest of the contract, so app code cannot call it by accident. A second, different handler for the same provider is ignored with a warning. Registration does not create native clients; connecting does.
