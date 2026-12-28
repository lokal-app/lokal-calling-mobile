# RN Calling demo

This Expo app consumes `@lokal-dev/react-native-calling` and follows the CMP demo’s screens and Inspector. The CMP demo stays unchanged. It has two calling providers, Agora and Stream. The Users screen picks one, and both phones must pick the same.

Application logic, models, backend code, plugins and tests use TypeScript (`.ts`). React views use `.tsx`.

## Source structure

| Directory | Owns |
| --- | --- |
| `src/backend` | Local backend simulation, room creation and recorded exchanges. |
| `src/controller` | Setup, saved session identity, call commands, permissions and Inspector exchanges. |
| `src/data` | Test users, partner choices and backend test settings. |
| `src/navigation` | Users, credentials, connecting, lobby and call routes; back handling. |
| `src/presentation` | Call phase, outcome and duration formatting. |
| `src/providers` | The seam between the app and a provider (`DemoProvider.ts`), the default SDK documents and the token-answer scenarios. |
| `src/providers/agora` | Agora's data, token signing and backend steps. |
| `src/providers/stream` | Stream's data, token signing and backend steps. `StreamDocuments.ts` holds every JSON shape. |
| `src/push` | Headless JS push simulation. |
| `src/sdk` | SDK startup, event recording and editable JSON documents. |
| `src/storage` | Saved users, partners and the last connected identity. |
| `src/timeline` | Commands, events, tokens, backend exchanges, state and SDK logs. |
| `src/ui/components` | Shared controls, avatars, headers, icons and lifetime choices. |
| `src/ui/inspector` | Timeline, State and Test data tabs. |
| `src/ui/screens` | Setup, lobby and active-call screens. |
| `src/ui/theme` | Shared colors, typography and spacing. |
| `scripts` | Optional simulated-push relay for local devices. |
| `app.config.ts` | Generates ignored test credentials from the workspace’s `local.properties` at build time. |
| `plugins` | Bundles the iPhone test ringtone during prebuild. |
| `modules` | Local native modules: `simulated-push` stands in for a push service, and `game-sound` plays a looping melody to test how a call mixes with other sound. |

`index.ts` installs SDK callbacks and push handling before registering React. Callbacks wait for saved settings to load, including a headless push start. Token signing and backend scenarios run locally in TypeScript inside the demo app. Saved choices exclude tokens; automatic reconnects use the last connected identity.

## Screens and test controls

Choose a built-in or custom user, review generated or manual credentials, and connect. Choose a partner in the lobby to call. The call screen follows incoming/outgoing, ringing, connecting, active, held and reconnecting state, with mute, audio route, accept, decline, cancel and hang-up actions. Back asks before ending a call or disconnecting.

The Inspector stays available on every screen:

- **Timeline:** All, Events, Commands, Logs, Tokens, Backend, State, This call and Errors filters, and a **Stream's own** chip that adds the lines of Stream's own library; UTC milliseconds, call groups, summaries, expandable raw payloads, Copy, Copy all and Clear. The last 1000 entries are kept, and Stream's last 3000 apart from them, so they don't push the SDK's out. A log line starts with its tag, as `<tag>`. A message from the backend is recorded as `backend message`. Token rows pair requests with answers; backend rows pair submitted input with output or an error. Recording also runs during headless JS.
- **State:** exact connection, call state/context/caller, last connect and call input/output with timestamps, provider reports and permissions. Raw cards can be hidden or copied and highlight changes for three seconds.
- **Test data:** view, edit, format, validate, save and reset connect data, call data and token answers. Modified documents apply from the next operation. Call IDs remain fresh.
- **Scenarios:** token lifetime and renewal answers (fresh, empty, invalid or error), push caller name/photo, cancel-push outcome, concurrent microphone requests, full-screen permission, SDK shutdown, disconnect during a call, last JS push and stale call handles.

The Users screen offers two providers, Agora and Stream. The credentials screen shows the backend's steps, with Retry when one fails.

**Agora.** The credentials screen has an **RTC channel** field, which starts as `rn-audio-demo`. Left as it is, or cleared, every call gets a fresh room of its own, so two calls at once never share one. A channel you type is every call's room. The starting name always means a room per call, even when typed again: for one shared room, type any other name. Either way the room goes to the recipient in the invitation, so the two phones need not match. Changing the field makes new tokens. With tokens entered by hand, the channel on screen is always the room, as those tokens are for it. Channel-scoped manual RTC tokens can use an explicit `provider_data.channel` in the Inspector’s Call data; omitting it keeps the room above.

**Stream.** The demo signs one user token for each user. A call needs nothing made first: its ID in Stream is the call's own ID. Stream creates a user when they first sign in, so connect both users once before one calls the other. User IDs go as text, where Agora's go as numbers. Calls use Stream's `default` call type. The call screen's **End as backend** plays the backend ending the call: it sends the call a custom event through Stream's server API, and both phones should end with `ENDED_BY_SERVER`. Set its ring times in Stream's dashboard as the [Stream guide](../../kmp/sdk/docs/stream.md) says, or calls answered late are dropped. Stream's JSON is not agreed with the backend yet. `src/providers/stream/StreamDocuments.ts` and the `stream` section of the package's `test-fixtures/backend-json.json` hold it, and `BackendJsonFixture.test.ts` fails when the two differ.

While typing, the header becomes compact and the fixed SDK status strip and closed Inspector preview are hidden. They return when the keyboard closes. An open Inspector fits above the keyboard.

## Push integration ownership

The consumer app owns FCM/PushKit registration, device-token lifecycle and backend token registration. The backend sends the pushes. The KMP Calling SDK handles forwarded calling payloads, Android call notifications and iOS CallKit presentation and actions; the RN package does not automatically install an FCM service or register PushKit.

Reuse an existing FCM service or native PushKit delegate and forward calling payloads to the SDK. For iOS VoIP pushes, call native `LokalCallingSdk.shared.handlePush(data:)` directly in the PushKit callback before completing it; do not wait for JavaScript. Consumer-owned examples are in the [RN package push guide](../lokal-calling-expo-sdk/README.md#pushes).

This demo supplies simulated push delivery only. Real FCM and PushKit consumer integration is not configured. A regular Simulator notification can test opening the incoming-call screen, but does not verify real VoIP wake-up or CallKit. Real iPhone tests remain blocked until consumer PushKit setup, entitlements, APNs delivery and a physical iPhone are available.

## Run

The build reads `AGORA_APP_ID` and `AGORA_APP_CERTIFICATE`, and `STREAM_API_KEY` and `STREAM_API_SECRET`, from the workspace-root `local.properties`, just like CMP. Expo config generates the ignored `LocalAgoraConfig.generated.ts` and `LocalStreamConfig.generated.ts`; do not commit them. One provider's keys are enough to test that provider. Missing keys build an app that reports the setup error when generating credentials; malformed Agora values stop the build without printing them. `DEMO_KEYS_FILE=/path/to/test.properties` selects another file.

All demo builds deliberately embed the test project's Agora certificate and Stream API secret. They are extractable from the app, including Release builds. This matches CMP's demo approach; production consumers should issue tokens on their own backend.

From this directory:

```sh
npm run android
```

Development builds need Metro, with `adb reverse tcp:8081 tcp:8081` for a connected Android device. There is no token server and no port 8790 to forward. Each device selects the same provider and a different user.

For a standalone Android APK:

```sh
npm run prebuild
npm run apk
```

The APK is `android/app/build/outputs/apk/release/app-release.apk`. It bundles JavaScript, local credentials and token generation; the recipient needs only the APK and internet access for calls between connected users. Rebuilding with changed keys replaces the embedded project credentials. The test build uses the generated Android project's debug signing key.

For optional simulated pushes between locally connected devices:

```sh
npm run push-relay -- --phone 1001=emulator-5554 --phone 1002=emulator-5556
# Or hand Android pushes to the headless JS task:
npm run push-relay -- --phone 1001=emulator-5554 --phone 1002=sim:<simulator-udid> --js-push
```

The demo logs ring/cancel payloads after the SDK emits the corresponding call events. The relay follows each payload's peer ID and uses ADB or `simctl push`; it is optional and does not issue tokens or call data. Simulators are receiving targets only. The Inspector can replay the last payload saved by the native simulated-push receiver while that app process is alive. Sending an APK to a remote tester does not supply FCM/PushKit wake-up.

After installing dependencies, rebuild the native app. For iOS, run `LANG=en_US.UTF-8 pod install` in `ios` first. Build simulators with normal signing: disabling signing can leave Agora’s embedded frameworks unsigned and cause a launch crash.

After each call, a dark bar above the Inspector says how the call went: its length, provider, direction and end. **Details** opens the call's summary on a page of its own: its fields with the JSON key each comes from, the timeline, what the provider measured, the provider's own numbers and the whole JSON, which can be copied. The bar stays until it is closed or the next call ends. During a call, a bubble on the call screen shows the numbers so far, from `LokalCalling.liveCallQuality()`; a tap opens its rows and two small graphs. The app also logs each summary as one line, `Call summary {...}`.

`npm run prebuild` applies the SDK plugins and copies `assets/test_ring.caf` into the iOS app. The test sound is the notification sound on Android and this bundled CAF on iPhone. `test_ring.caf` is a 3-second tone generated for this project, not a recording or a system sound.

Caller photos in the test documents come from `https://ui-avatars.com`, a third-party service that draws a tile with the test user's initials. The app sends it the test user's name. It is here only to show the SDK loading a caller's photo.

The app icon is the CMP demo's handset with RN lettering, kept as `assets/app-icon-rn.svg` (the handset glyph is from Phosphor Icons, under the MIT licence in `assets/app-icon-LICENSE.txt`): `assets/app-icon-rn.png` (iOS, and Android's legacy icon) and `assets/app-icon-rn-adaptive.png` with the navy background (Android's adaptive icon), set in `app.json`. Prebuild generates the platform sizes.

## Checks

```sh
npm run typecheck
npm test
```

From the parent directory:

```sh
npm --workspace @lokal-dev/react-native-calling test
```

Tests cover saved identities, reconnect races, cancelled room preparation, edited JSON, token-answer modes, failed credentials and retry, Stream's data against the backend JSON fixture, local credentials without HTTP or Node globals, simulated push payloads and relay parsing, timeline filtering and lossless export. Tests use dummy keys.

The demo has no HTTP backend routes. `src/backend` simulates backend operations on the phone: connect data, token answers and each call's room.
