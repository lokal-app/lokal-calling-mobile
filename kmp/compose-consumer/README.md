# Lokal Calling CMP demo

Independent Android/iOS consumer of the SDK version selected in `gradle/libs.versions.toml`, from Lokal's Maven repository, or from Maven Local when that version was built on this computer. The published host plugin selects Agora and integrates the `LokalSdkUmbrella` product from `shared/build/lokal/LokalSdkUmbrella`. This package contains the host XCFramework and official Agora SPM products.

Both platforms start at user selection. Choose either user explicitly, review the channel and audio settings, then connect. Navigation separates credentials, connecting, lobby and call screens. The call screen covers the console like a phone's: the other person's photo or letter and name, the call's status and clock, and round Mute, Speaker (or the sound's route), Decline and Accept, or End buttons; the Inspector stays at the bottom. It shows from the moment a call starts or rings until it ends. Back cancels a connection or confirms before disconnecting/ending a call. Android's `DemoApplication` owns the controller for the app's whole life, so it survives rotation and the screen being swiped away; nothing shuts the SDK down when a screen closes. Leaving the app only stops a running device smoke test.

## Connecting with no screen

Who can be called is the backend's business (an expert's on/off switch lives there); the demo has no switch. A connected phone rings while the app runs, with a call notification on Android when the app isn't on screen. A phone whose app isn't running is woken by the backend's push (see "Simulated push").

The controller sets both of the SDK's callbacks once, when it's created: tokens, and connect data for the SDK's own connects (for a push, or to reconnect after the connection drops for good). Both use the last connected user, which Android saves, so a push that starts the app connects as that user. Disconnecting stops the SDK reconnecting by itself until the next connect. The SDK opens `MainActivity` through the deep link `lokaldemo://call?call_id=<id>` (in the manifest). `MainActivity` collects `LokalCallingSdk.openedForCall` and records the call it gives; the call screen follows `currentCall` anyway.

## Simulated push (Android, debug builds)

The demo stands in for a backend that wakes the callee with a push, with adb instead of FCM.

- **Caller side:** once the SDK reports `OutgoingCall`, the demo logs the push the backend would send, in the SDK's format (`push for the backend: {...}` in the timeline). It doesn't push at `call()`, because the microphone prompt may still be open then, or the call may fail. If the call then ends or fails before it's answered, for any reason, it logs a cancel. The connect data sets `push_wakes_callees`, so a call to a phone that can't be reached keeps ringing while the push wakes it. Set it to `false` in Test data to get `UNREACHABLE` at once. The ring push expires with the connected session's `invitation_timeout_millis` (Agora's 30 s by default). To ring longer, raise it in Test data on both phones: the callee caps the ring at its own timeout.
- **Compare a call:** `python3 tools/compare_call.py <serial> <serial>` reads the last call's summary from both Android phones' logs, which the demo writes as one JSON line. It checks each summary against itself (the totals against the timeline, the bitrate against the bytes) and the two against each other (duration, bytes sent and received, talk time). Loss, delay and the network grade are each phone's own link, so they are shown side by side and not compared. Run it soon after the call: a phone's log rolls over.
- **Relay:** `python3 tools/simulate_push.py <serial> <serial>` watches both phones' logs and delivers each push to the other phone. Before each delivery it puts the app on Android's temporary allowlist for 10 s, as a high-priority FCM message does, so a dozing phone can still connect.
- **Callee side:** the debug-only `SimulatedPushReceiver` hands the push's data to `LokalCallingSdk.handlePush`, as an app's FCM service would.

Limits: it reaches an app that isn't running, as FCM does. It can't reach an app the phone has frozen: Vivo holds the broadcast until the app runs again, while FCM comes from Google Play services, which phone makers usually let through. Like FCM, it can't reach a force-stopped app.

### Real VoIP pushes (iPhone, debug builds)

A real iPhone can be the receiving phone, through Apple's push service. It needs a paid Apple team:

1. Build the app signed with your team and with `iosApp/VoipPushTest.entitlements`, which holds the push entitlement. Normal builds don't use that file. With `xcodebuild`, add `-allowProvisioningUpdates DEVELOPMENT_TEAM=<team ID> CODE_SIGN_ENTITLEMENTS=VoipPushTest.entitlements` to the build command.
2. Run the debug build on the iPhone. It prints `VoIP token: ...`.
3. Start the relay with the token as the receiving phone, and an APNs auth key from the same team:

```sh
APNS_KEY_FILE=~/AuthKey_ABC123.p8 APNS_KEY_ID=ABC123 APNS_TEAM_ID=<team ID> APNS_TOPIC=<bundle ID>.voip \
    python3 tools/simulate_push.py <serial> apns:<token>
```

Rings go out as VoIP pushes to Apple's sandbox, which wake a closed app. Cancels aren't sent: every VoIP push must show a call.

An iOS simulator can receive too: name it `sim:<udid>` or `sim:booted`. Its pushes arrive as notifications, which reach the app when it's in front or when the user opens one. A simulator's own pushes aren't relayed.

## Test sound and caller photos

- **Test sound:** `iosApp/Sources/test_ring.caf` is a 3-second tone generated for this project, not a recording or a system sound.
- **Caller photos:** the demo's push and call documents point at `https://ui-avatars.com`, a third-party service that draws a tile with the test user's initials. The demo sends it the test user's name. It is here only to show the SDK loading a caller's photo.

## Local build credentials

Add your own Agora project's App ID and App Certificate to the workspace-root `local.properties` (`../../local.properties` from this demo):

```properties
AGORA_APP_ID=your_agora_app_id
AGORA_APP_CERTIFICATE=your_agora_app_certificate
```

For Stream, add your own Stream app's API key and secret to the same file:

```properties
STREAM_API_KEY=your_stream_api_key
STREAM_API_SECRET=your_stream_api_secret
```

Stream's keys are optional too: the demo builds without them, and its credentials screen then asks for an API key and a user token. Both devices must use the same Stream app. The secret is compiled into every demo build, Release included, and can be extracted from the app, as Agora's certificate can: use a test Stream app, and share a build only if you accept that. [The Stream guide](../sdk/docs/stream.md) has the ring time to set in Stream's dashboard.

This shared credential file is ignored by Git and the React Native test app reads it too. Keep Android `sdk.dir` in this demo's own `local.properties`; no Agora entries belong there. Both devices must use the same Agora project, with RTC and Signaling enabled, and select different demo users. No platform chooses a default user.

## Test users

Four users are built in, as two pairs: User A `1001` with User B `1002`, and User C `1003` with User D `1004`, so two calls can be tested at once. **Add a user** on the user screen takes any other ID, with an optional name. Agora needs no setup for a user, in the Console or by API: a token for its ID is enough, and the demo makes it. Each user calls a partner, the other one of its pair by default; choose another in the lobby. Added users and chosen partners are saved on the phone (SharedPreferences, UserDefaults), with the last connected user, so a push restart connects and calls the same way. An incoming call shows its real caller, whoever the partner is.

Gradle generates internal configuration for common Kotlin from these properties. Swift and Android do not load user/token JSON. The shared demo generates a fresh combined RTC + RTM AccessToken2 when connecting, starting a call, reconnecting, and whenever the SDK's credential callback requests tokens. Media requests use the SDK's actual call channel, including incoming calls. Tokens expire after one hour; existing SDK expiry callbacks request fresh credentials and renew the corresponding Agora scope. There is no server to start. On the credentials screen, **Refresh token** generates a new token for the selected user and channel. **Enter tokens manually** exposes App ID, RTM token and RTC token fields; these values are preserved for connections, calls and token requests. Replace expired manual tokens yourself. Refresh token switches back to automatic generation. Editing the channel generates a matching token only in automatic mode.

All demo builds, including Release, deliberately embed the developer's certificate, which can be extracted from the compiled app. Use your own test project and only share binaries whose credential exposure you accept. Keep credentials and generated build output out of Git. Each provider's keys are optional: without Agora's, the demo still builds, and shows a **Set up Agora** card with the steps and the lines to copy into `local.properties`. Malformed values (not 32 hexadecimal characters) still fail the build, without printing them. To check a build without keys, pass another file: `./gradlew :androidApp:assembleDebug -PdemoKeysFile=<path>`.

The Inspector's Test data JSON remains editable for SDK testing. An edited connect/call/token-answer document overrides its generated default until reset, so a manually saved token answer can intentionally prevent successful automatic renewal. Reset it to restore generated answers.

Token serialization, signing-key derivation, and credential-request handling live in common Kotlin, in `shared/.../providers/agora/`. Platform implementations provide HMAC-SHA256 and zlib compression. `LocalTokenSource.kt` retains the upstream token builder license; the deterministic test vector was produced using Agora's official AccessToken2 Python implementation.

## Providers

The demo is written for any calling provider. Everything a provider decides is in one class per provider, under `shared/.../providers/`: its setup fields, how it makes tokens and answers the SDK's token requests, the data `connect()` and `call()` send, the ring push's data, how long a call rings, and how to read a call's partner. The rest of the demo (users, screens, Inspector, timeline, pushes, smoke tests) reaches a provider only through `DemoProvider`. There are two: **Agora** (`providers/agora/AgoraDemoProvider.kt`) and **Stream** (`providers/stream/StreamDemoProvider.kt`). The Inspector's State tab has a **Play game sound** button, which loops a game's music (on Android with the game usage; on iOS through an `AVAudioEngine` that leaves the audio session alone), to hear how a call meets an app's own sound. The user screen's **Providers** chips pick the providers this phone signs in to, and the choice is saved with the last user; see [Two providers at once](#two-providers-at-once).

**The provider's backend.** The demo has no backend; each provider's `DemoBackend` plays it in the app: whether a user exists or needs creating, issuing credentials (and answering the SDK's token requests), and preparing a call, such as making a room. Every job may take time and fail. The credentials screen lists them as **Backend steps** (Retry on a failure, Create for a missing user), each job is in the timeline as a `backend` entry (filter **Backend**), and the provider's capabilities decide which controls show: user creation, token lifetimes, typing tokens by hand, invalid-token answers, and call preparation. Agora's backend needs no user setup and no room, and signs tokens locally, so its steps finish at once.

A user's setup (`DemoSetup`) is the user, their partner, and the provider's field values by key. The credentials screen draws the provider's fields: **settings** (Agora's channel) are always editable, and changing one makes new credentials; **credentials** (Agora's App ID and tokens) are made by the demo, and editable only with **Enter tokens manually** on.

**Agora's room.** The credentials screen's **RTC channel** field starts as `cmp-audio-poc`. Left as it is, every call gets a room of its own, named by its call ID, so two calls at once never share one. A channel you type is every call's room. The starting name always means a room per call, even when typed again: for one shared room, type any other name. With tokens entered by hand, or a token edited in the call document, the channel they name is kept, as those tokens are for it.

### Two providers at once

The home screen's **Providers** chips pick what this phone signs in to: each chip is on or off, and both start on. A connect signs the user in to every picked provider, with one connect document. With no chip on, the user rows are off. The first chip picked is the provider on screen: the credentials form and the test documents are its own, and the others use their defaults. To edit another provider's, drop the first chip and pick it again, so it goes last. The two phones may pick differently, to test a call on a provider one of them lacks.

The lobby has a call button for each picked provider, **Call on Agora** and **Call on Stream**, each with its login under it. A tap plays a backend that picked that provider for the call. A button stays on while its provider is offline: that call shows the failure. With two providers the lobby also has:

- **Backup call.** On: a call that fails on its provider before it connects is made again on the other, as a new call with a new call ID (`backend/CallRouter.kt`).
- **Let the backend pick.** The backend's own A/B split: the chosen share of calls on Agora, the rest on Stream.

The SDK never picks or switches provider itself.

A failure shows as one red line above the Inspector. A tap opens the whole message on a page of its own, where it can be copied.

After each call, a dark bar above that line shows how the call went: its length, provider, direction and end reason. **Details** opens the call's summary on a page of its own: the timings in words, the error if it failed, and then the `CallSummary` object that `LokalCallingSdk.callSummaries` gave the app, field by field. The bar stays until it is closed, the next call ends or the phone connects again.

The summary page also draws the call's timeline as a line, from its start to its end: each event at its time, a coloured stretch while the call was muted, on hold or reconnecting, and a dot where packet loss began, was worst and cleared. Below it are the provider's own numbers (`providerStats`) as formatted JSON, with what each key means. A tap on a row says what the value is and names its SDK field.

During a call, a bubble on the call screen shows the numbers so far, from `LokalCallingSdk.liveCallQuality`: the network grade, who is speaking, loss, delay and bitrate, with small graphs that can be touched to read a value at its time.

The Inspector's **Backend switches** test one provider failing while the other works: **Agora gets a refused token** and **Stream gets a refused token** replace that provider's tokens in the connect data, a call's data and token answers.

The Inspector's **State** tab has a login card for each picked provider, the providers and their status both as objects and as the JSON the backend reads, and a **Credential requests** card with how many token requests the SDK made and the last one. Its **Call options** card holds the same five switches as the credentials screen. The **Timeline** has an **Errors** filter. The connect data in **Test data** lists every calling setting, so each timeout can be edited. Token lifetimes go down to **1 min**, to test renewal fast.

## Opt-in Debug smoke test

Launch hooks require an explicit user; they never select a platform default. For example, use iOS arguments `--calling-smoke --calling-smoke-user 1002`, then Android boolean intent extra `callingSmokeTest=true` and string extra `callingSmokeUser=1001`. These options are ignored in Release.

The runner checks invitation acceptance, both RTC joins, mute/speaker, hangup and disconnect. It does not establish audible voice quality. Normal app launches never start the runner.

## Navigation

Both devices open **User selection → Credentials → Connecting → Lobby → Call**, with no platform default user. The credentials screen has a **Refresh token** button and an **Enter tokens manually** switch with App ID, RTM token and RTC token fields. Automatic generation is the default; manual tokens stay as entered until replaced or automatic generation is restored.

The installed demo is named **CMP Lokal Calling**. Its launcher icon combines a handset, call waves, CMP lettering and Calling SDK text. The first screen restores the CMP badge and provides user cards and a two-device test guide.

Android and iOS use opaque pages with eased horizontal slide transitions for forward and back navigation, without fades. The toolbar keeps a fixed height during route changes. Compose Navigation owns the back stack. Toolbar back, Android system back and iOS back handling share one policy:

- Credentials: return to user selection and invalidate pending permission callbacks.
- Connecting: cancel connection and return to credentials.
- Lobby: confirm before disconnecting and returning to credentials.
- Incoming/active call: confirm before declining/ending that exact call; remain connected in the lobby.
- Root user selection: allow the platform to leave the app.

Android retains the presenter through rotation; iOS retains it in a StateObject. Leaving the app only stops a running device smoke test. Navigation arguments contain route names only; credential inputs remain in the demo presenter. See [Compose Navigation documentation](https://kotlinlang.org/docs/multiplatform/compose-navigation.html).

## Demo identity

Installed name: **CMP Lokal Calling**. The user-selection screen identifies Compose Multiplatform and Calling SDK. Android and iOS use the same CMP handset icon, kept as `assets/app-icon-cmp.svg`. Its handset glyph is from Phosphor Icons, under the MIT licence in `assets/app-icon-LICENSE.txt`. Android and iOS navigation uses opaque screens and eased horizontal slides without fade transitions.

## Dependency ownership

`gradle/libs.versions.toml` owns demo dependency and plugin versions; `calling-sdk` selects the published SDK/plugin version. The shared Gradle configuration selects typed `AGORA` in the `calling` block; `lokalSdkHost.ios` declares the host XCFramework name, Xcode project, Info.plist and iOS minimum version. Run `:shared:lokalStageKotlinXCFrameworkDebug` once before initial Xcode package resolution. Subsequent Xcode builds stage the matching framework configuration and sync Compose resources through the generated scheme pre-action. Vendor SPM pins belong to the SDK's provider contributor.

The demo selects SDK/plugin `1.0.0-rc.2`.

The demo uses only `LokalCallingSdk`; it imports nothing from the Agora module. `TestDocument` (in `sdk/TestDocuments.kt`) stands in for the host's backend: the local user configuration becomes the three backend responses an app would receive.

- **Connect data:** the demo's `ConnectRequestProvider` stands in for the backend fetch. The connect action hands it the backend's connect data (the Connect data document: `settings` and `providers`, edits included), read with `ConnectRequest.fromJson`, and calls `LokalCallingSdk.connect()`, which asks for it. The SDK's own connects get the last connected user's data, with fresh tokens. Audio credentials are supplied with a call or through the credential callback.
- **Call data:** the demo's backend answers with `call_id` (fresh every time), `provider` and the call document (`provider_data`, `push_wakes_callee` and `metadata`); `LokalCallingSdk.call(callData)` reads it and starts the call with `peer_id`, `channel_name` and `rtc_token`. It also sends the caller's name as `metadata`, which the other phone shows while ringing; a real app would confirm that name with its backend instead of trusting it. It returns a `CallHandle` with call-specific commands and a single state flow.
- **Credentials:** `LokalCallingSdk.setCredentialProvider` answers token requests with a `CredentialAnswer`. The demo generates a fresh combined token for the requested user and channel; the SDK consumes the token for its requested scope.

Screens observe Agora's entry in `LokalCallingSdk.connections` for the connection state. They recover the latest handle through `LokalCallingSdk.currentCall`, observe its data-only `state` for audio settings and the call's start (`connectedAtMillis`, from which the call screen runs its own clock), and switch on the sealed `status` for `Idle`, `Ongoing`, `Ended` and `Failed`. Ongoing controls use the recovered handle, including `PREPARING`; incoming controls use that same handle or the one exposed by the incoming event. The mute button calls the SDK's toggle. The audio button is a speaker on/off button with two outputs and a list with more; both call `audio.select`. While a call rings on the phone's own incoming-call screen (CallKit; `systemIncomingCallVisible`), the demo stays where it is and shows its call screen once that clears. Back confirmation retains the call ID to avoid ending a replacement call. A switch on the connect screen sets `LokalCallingSdk.startOnSpeaker`. The demo asks for the microphone when connecting, through Lokal Core's `Permissions.request(Permission.Microphone)`, but connects whatever the answer; the SDK asks again when calling or answering. Going to the background changes nothing in the SDK; Agora reconnects by itself on return. Screens do not create or own SDK sessions. Terminal call outcomes remain available after provider disconnects.
