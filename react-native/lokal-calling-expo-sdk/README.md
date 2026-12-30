# @lokal-dev/react-native-calling

The React Native (Expo) package for the Lokal Calling SDK. Its version is the Calling SDK version it builds on.

It gives JS the SDK's API: connecting, calls, permissions and pushes. The SDK does the calling natively, and has no UI of its own beyond Android's call notifications and iOS's CallKit. Behaviour is the native SDK's, so its guides have the details: [connecting](https://github.com/lokal-app/lokal-calling-mobile/blob/main/kmp/sdk/docs/integrating-the-sdk.md), [calls](https://github.com/lokal-app/lokal-calling-mobile/blob/main/kmp/sdk/docs/calls.md), [the push format and ringing in the background](https://github.com/lokal-app/lokal-calling-mobile/blob/main/kmp/sdk/docs/receiving-calls.md), and [what the backend sends](https://github.com/lokal-app/lokal-calling-mobile/blob/main/kmp/sdk/docs/backend-contract.md). This README covers what is different in JS.

It builds on `@lokal-dev/react-native-core`, which holds the app's one Kotlin project and the logger. Set a Core logger to see the SDK's logs. Its non-fatals are the native SDK's (see [Logging and Core runtime](https://github.com/lokal-app/lokal-calling-mobile/blob/main/kmp/sdk/docs/integrating-the-sdk.md#logging-and-core-runtime)), plus `bridge_record_failed` on iOS: a call or backend message that couldn't be turned into JS data, so JS didn't get it (a backend message still comes, with an empty body).

## Setup

Both packages are on npm. It needs Expo SDK 54 or later and iOS 15.1 or later, as Core does.

Install Calling with Core, then list both plugins in `app.json`, **Core first**. This release is built on Core `1.0.0-rc.9`; a newer Core of the same major version works too. With an older Core, or one on another major version, the build stops and names the version to use:

```bash
npm install @lokal-dev/react-native-core@1.0.0-rc.9 @lokal-dev/react-native-calling@1.0.0-rc.2
```

The package holds no Kotlin libraries. The app's build takes the Calling SDK from Lokal's Maven repository, `https://maven.getlokalapp.com`, at this package's version. Core's plugin adds that repository to the app's Gradle files.

```json
{
  "expo": {
    "plugins": [
      "@lokal-dev/react-native-core",
      ["@lokal-dev/react-native-calling", { "providers": ["agora"], "callUrl": "myapp://call" }]
    ]
  }
}
```

- `providers` (required): the provider modules the app includes, by code: `agora`, `stream`, or both, as in `["agora", "stream"]`. An app with both takes each call on the provider its call data names. As in Calling's Gradle DSL, the app names them; prebuild fails without them. Prebuild writes them to the Gradle property `lokalCallingProviders`. This package's `kmp/lokal-sdk.gradle.kts` reads it and sets Calling's Gradle DSL, `configure<LokalCallingSdkExtension> { providers = … }`, the same DSL a Gradle app sets. An unknown code fails the build and names the known ones.
- **Stream** needs nothing more in `app.json`. On Android the build adds Stream's Maven repository. On iOS it adds Stream's Swift package. The data your backend sends for Stream passes through this package unread, as Agora's does. Stream's user IDs are strings, such as `"1001"`, where Agora's are numbers. The [Stream guide](https://github.com/lokal-app/lokal-calling-mobile/blob/main/kmp/sdk/docs/stream.md) has what the backend must set up.
- **Android:** the SDK runs on Android 7.0 (API 24) and later, React Native's default minimum, so the plugin leaves `minSdkVersion` alone. The SDK brings its own manifest entries, such as its permissions and services.
- `callUrl` (optional, Android): the deep link the SDK opens for a call, such as `myapp://call`. Lowercase, with no query. The plugin writes it to the manifest meta-data `com.lokalapps.sdk.calling.CALL_URL` and adds an intent filter for it to the main activity. The call notification, its full-screen alert and Answer then open the app through it. The link is only a signal to show the call: no data is read from it, since any app can open it. Get the call with `addOpenedForCallListener` or `useOpenedForCall` (below), which also gives the call that started the app. Without `callUrl`, the SDK opens the launch activity, and the app shows `currentCall()` itself.
- `notification` (optional, Android): restyles the SDK's call notifications, the incoming call and the call in progress. Each part is optional; unknown keys fail prebuild, so a typo doesn't pass silently.

  ```json
  "notification": {
    "color": "#1E88E5",
    "icon": "./assets/call-notification.png",
    "ongoing": { "title": "Acme call", "text": "Tap to return to the call", "channelName": "Calls" },
    "incoming": { "title": "Incoming call", "unknownCaller": "Someone", "channelName": "Incoming calls" }
  }
  ```

  `color` is the accent (`#RRGGBB` or `#AARRGGBB`). `icon` is the small icon: a white shape on a transparent background, as `.png`, `.webp` or a vector `.xml`, relative to the project. `ongoing.title` shows only when the caller has no name, as on a call the app placed. Answer, Decline and Hang up aren't here: Android's call style shows its own, in the phone's language. Android 12 also shows its own second line ("Incoming call", "Ongoing call") instead of `incoming.title` and `ongoing.text`; Android 16 shows yours. The plugin writes them as the app's Android resources (`strings.xml`, `colors.xml`, `res/drawable`), which replace the SDK's, so they apply before any JS runs, as when a push wakes the app. For other languages, add `values-<lang>/strings.xml` with the same names (`lokal_calling_notification_title` and so on; see [Receiving calls](https://github.com/lokal-app/lokal-calling-mobile/blob/main/kmp/sdk/docs/receiving-calls.md#receiving-calls)). Changing or removing them needs a new prebuild and build; a removed one goes back to the SDK's. iOS has no notifications of the SDK's own: CallKit shows the call; its icon and Recents are the options `callKitIconName` and `showCallsInRecents`.
- **Android, over the lock screen:** the SDK lets the app's screens show over the lock screen and turn the screen on, from the ring until the call ends, then takes it back. The plugin changes no lock-screen attribute. **So while a call rings or is going on, your app can be seen and used without unlocking the phone:** a React Native app is one activity, so that means every screen. Show the call screen first. Before any way out of it leads to something private (a button, the back gesture, a tapped notification, a deep link), ask Android to unlock with Core's `LokalCore.requestUnlock()`:

  ```ts
  import { LokalCore } from '@lokal-dev/react-native-core';

  if (await LokalCore.requestUnlock()) navigation.navigate('Wallet');
  ```

  Android shows its unlock screen, and the answer is true once the user unlocks, or false if they back out. A phone that isn't locked gives true at once, and so does iOS. Android 7 can't ask for an unlock, so there it gives false while the phone is locked; tell the user to unlock the phone first.
- **iOS:** Calling's Gradle plugin adds `audio` and `voip` to `UIBackgroundModes`, and a default `NSMicrophoneUsageDescription` if the app has none. It never changes the app's own values.

Then run `npx expo prebuild`.

Changing or removing `callUrl` updates the manifest on a normal prebuild; `--clean` isn't needed.

## Providers: set them in `index.ts`

The SDK asks your app for two things: your backend's connect data, and fresh tokens. Set both functions **at the top level of the app's entry file**, before the root component:

```ts
// index.ts
import { registerRootComponent } from 'expo';
import { LokalCalling } from '@lokal-dev/react-native-calling';
import App from './App';

LokalCalling.setConnectRequestProvider(async () => {
  // Tell the backend which providers this app includes. It answers with connect data, or null when logged out.
  return backend.callingConnectData(LokalCalling.configurableProvidersJson());
});

LokalCalling.setCredentialProvider(async (request) => {
  // Send request.provider and request.data to your backend as they are; return its JSON object.
  return backend.callingCredentials(request);
});

registerRootComponent(App);
```

- **Why the top level.** A push can start the app with no screen, so no component mounts. The SDK also connects by itself when a connection drops for good. Both need your functions.
- **Return the parsed JSON object,** as your backend sent it. The SDK reads it natively. Data it can't read fails the connect with `INVALID_CONFIGURATION`, naming the bad key.
- **The connect request provider** returns null when there's no data, for example when the user is logged out. Throw when your backend failed: the SDK tries again later.
- **The credential provider** throws when it has no tokens; the provider then decides what to do.
- **Set each one once.** Removing the connect request provider (`null`), or setting another function, drops a connect still waiting for its answer: that `connect()` returns `INVALID_STATE`. Removing it and setting it again, for example from a React effect's cleanup, counts too.
- **Waiting for JS.** The SDK may ask before JS has set a function: native waits up to 30 s for it, then up to 30 s for the answer. After that, the question fails as if your backend did.
- **A JS reload** fails any question still waiting. The reloaded JS sets its functions again, at the top level.
- Pass null to remove a function.

## Checking the accept with your backend

`setCallStepHandler` lets your backend check each accept, for example to mark the booking answered, or to refuse a booking that has already closed. Set it at the top level of `index.ts`, with the providers: a call can be accepted from its notification, or in CallKit, before any screen opens.

```ts
LokalCalling.setCallStepHandler(async (step) => {
  if (step.kind === 'ACCEPT') return (await backend.accepted(step.call.callId)) ? 'go' : 'stop';
  await backend.notConnected(step.call.callId, step.reason, step.error); // NOT_CONNECTED
  return 'go';
});
```

- **`ACCEPT`:** the user accepted. `'go'` lets the call go on; `'stop'` ends it as `REFUSED` on both phones. A throw, or no answer within `call_step_timeout_millis` (10 s by default), fails it. The backend's `call_step_mode` says when the SDK answers:
  - **`'parallel'`** (the default): the SDK doesn't wait. It answers and joins the audio at once, and asks your handler at the same time. When your backend answers slower than the audio joins, a refused call may connect for a moment.
  - **`'sequential'`:** the SDK answers only after `'go'`. Until then the call shows `CONNECTING`, and still rings on the caller's phone. A refused call never connects. The audio starts later, by your backend's answer time, plus JS's start time when the accept woke the app. A hang-up while waiting declines the call. The ring timeout still runs, so a call accepted just before it may end `NO_ANSWER` while waiting.
- **`NOT_CONNECTED`:** a call whose accept got `'go'` ended before both phones had audio. `reason` or `error` says why. It comes once, after the accept's answer. Tell your backend, so it can close the call. The answer is ignored.
- **The phone remembers that the app has a handler.** After a restart, a call accepted before JS runs waits for JS to set it again, as the providers do. Without a handler, the default, an accept goes on as usual. `null` removes it, and the phone forgets it.

## Messages from your backend

Your backend can send the app its own messages, such as "game switched", over the provider's connection (see [Messages from your backend](https://github.com/lokal-app/lokal-calling-mobile/blob/main/kmp/sdk/docs/backend-contract.md#messages-from-your-backend)). Each message's `app` part comes to this listener, unread, as an object:

```ts
// index.ts, at the top level. Messages that come before this runs, as when a push started the app, are kept for
// this first listener: the newest 20, and each only once. A provider's are dropped when it's disconnected,
// so one user's messages never reach the next.
LokalCalling.addBackendMessageListener(({ provider, body }) => {
  if (body.type === 'GAME_SWITCHED') games.switchTo(body);
});
```

They come only while the provider is connected. When your backend ends a call this way, the call ends with `ENDED_BY_SERVER`.

## Connecting

```ts
const result = await LokalCalling.connect();
if (result.type === 'applied') {
  // One outcome per provider: { type: 'online' }, 'offline', 'after_call', or { type: 'failed', error }.
  console.log(result.providers.agora, result.unknownProviders);
} else {
  console.log('No connect data:', result.error.message); // type 'no_data'
}

const subscription = LokalCalling.addConnectionsListener((connections) => {
  // By provider code. An app with Stream reads connections.stream the same way.
  console.log(connections.agora.state, connections.agora.error); // CONNECTED, RECONNECTING, …
});
subscription.remove();
```

- **`connect()`** after login, when the app opens, and before each call. When every provider the latest connect data listed is already connected, it resolves at once, without asking your backend. Otherwise it asks your connect request provider and applies the data. Pass `{ forceFetchConfig: true }` to ask the backend anyway, for example when you know its settings or providers changed.
- **`connections()`** gives every provider's login status now; the listener hears each change.
- **At logout,** call `disconnect(provider)` for each provider (it rejects a code the SDK doesn't know), or `shutdown()` to also free the native SDKs. Never call `shutdown()` when a screen closes.
- **`providerStatus()`** says which providers can take a call now; send `providerStatusJson()` to your backend when starting a call. **`configurableProviders()`** lists the providers the app includes; send `configurableProvidersJson()` when asking for connect data, and with the push token. The `…Json()` functions give an object with the backend's keys (`calling_sdk_version`, `reason_code`, …), typed `ProviderStatusReportJson` and `ConfigurableProvidersJson`. The Kotlin SDK makes it, so it's the same on Android, iOS and React Native. Don't send `providerStatus()` or `configurableProviders()` themselves: their keys are camelCase, and the backend's are snake_case.

## Timeout configuration

Return these optional fields in the connect request provider's `settings` object. KMP validates them and applies the same behavior on Android and iOS. The values shown are the defaults:

```ts
import type { CallingSettings } from '@lokal-dev/react-native-calling';

const settings: CallingSettings = {
  incoming_call_ring_timeout_millis: 30_000,
  call_reconnect_timeout_millis: 30_000,
  disconnect_detection_timeout_millis: 10_000,
  provider_connection_timeout_millis: 15_000,
  call_media_connection_timeout_millis: 20_000,
  credential_request_timeout_millis: 10_000,
  call_step_timeout_millis: 10_000,
  call_summary_max_samples: 0, // the most timeline samples a summary your uploader gets may keep; 720 keeps all
  android_telecom_enabled: true, // false stops Android registering calls with Telecom; iOS ignores it
  call_step_mode: 'parallel', // or 'sequential': see [Checking the accept with your backend](https://github.com/lokal-app/lokal-calling-mobile/blob/main/kmp/sdk/docs/backend-contract.md#checking-the-accept-with-your-backend)
};

LokalCalling.setConnectRequestProvider(async () => {
  const data = await backend.callingConnectData(LokalCalling.configurableProvidersJson());
  // Null stays null: it means there's nobody to connect, as when the user is logged out.
  return data && { ...data, settings };
});
```

Every timeout field accepts positive whole milliseconds; ring timeout is limited to 60000. `call_summary_max_samples` is a count, 0 or above. Omit any field to use its native default. Ring timeout limits unanswered calls; reconnect timeout limits overall recovery. Disconnect detection requests the provider's peer-silence interval and counts toward recovery time; native callback timing may vary. Keep detection shorter than the reconnect window. Provider connection limits sign-in, media connection limits audio startup after acceptance, credential request limits credential fetch or renewal, and call step limits the wait for your accept check.

Reconnect with new connect data to change settings. Existing operations retain their deadlines; later operations use the new values. Disconnect detection changes on the next audio join. Use consistent settings on both peers. The old `ring_timeout_millis` and `reconnect_timeout_millis` keys have been replaced without aliases.

## Exclusive incoming-call presentation

Read `state.systemIncomingCallVisible` from `useCallState(call)`. When true, CallKit owns the incoming call; hide the app's incoming-call screen. The flag is included in the first incoming snapshot and clears on answer, end, or failed native presentation. After answer, show the normal in-call controls. The RN demo follows this rule; disabling foreground ringing leaves its incoming screen visible instead. Android's foreground incoming UI continues to use the app screen.

On iOS, every outgoing call and an incoming call answered on CallKit's screen is a CallKit call: it shows on the lock screen with End, Mute and Speaker, and a mobile call can hold it. Keep showing your own call screen. [The Calls guide](https://github.com/lokal-app/lokal-calling-mobile/blob/main/kmp/sdk/docs/calls.md#calls-in-callkit-on-ios) has the details.

On Android 8 and newer, every call is registered with Android's Telecom: a headset, a watch or a car can answer and end it, a mobile call holds it, and Android owns its audio route. Your code doesn't change. [The Calls guide](https://github.com/lokal-app/lokal-calling-mobile/blob/main/kmp/sdk/docs/calls.md#calls-in-telecom-on-android) has the details.

## App options

The app's own choices for calls: `LokalCalling.options` reads them, and `LokalCalling.configure` changes the keys you pass. The SDK saves them on the phone, so a call that wakes a closed app uses them too; set them at the top level of `index.ts`, and again when the user changes one.

```ts
LokalCalling.configure({ startOnSpeaker: true, endCallWhenAppClosed: true });
LokalCalling.configure({ ringtone: 'ring.caf' }); // the other options keep their values
LokalCalling.configure({ ringtone: null });       // back to the phone's ringtone
LokalCalling.options; // { startOnSpeaker, foregroundRingingEnabled, ringtone, endCallWhenAppClosed, showHangUpInNotification, callKitIconName, showCallsInRecents }
```

| Option | Default | What it does |
|---|---|---|
| `startOnSpeaker` | `false` | Calls start on the speaker instead of the earpiece. Applies to calls that start after it. |
| `foregroundRingingEnabled` | `true` | The SDK rings while the app is open (below). |
| `ringtone` | `null`, the phone's | The sound for incoming calls. Android: a sound URI, such as `android.resource://<package>/raw/<name>` or a `content://` URI from the ringtone picker; one that can't play falls back to the phone's. iOS: the name of a sound file in the app's bundle, such as `ring.caf` (`.caf`, `.aiff` or `.wav`, under 30 s), which CallKit plays; one that isn't in the bundle falls back to the phone's. So set a different value on each platform. Blank counts as `null`. |
| `endCallWhenAppClosed` | `false` | Closing the app hangs up the call the user placed or answered (below). |
| `showHangUpInNotification` | `true` | Android: the call in progress notification has a Hang up button. False: a plain notification with the caller and the time. No effect on iOS. |
| `callKitIconName` | `null`, none | iOS: an image in the app's bundle or asset catalog that CallKit's screen shows as the button that opens the app. A single-color template, 40 by 40 points. Add it to the iOS project (for example with `expo-asset` or an asset catalog). |
| `showCallsInRecents` | `false` | iOS: calls appear in the Phone app's Recents. Tapping one opens the app with a start-call user activity, which the SDK doesn't handle. |

A key left out, or set to `undefined`, keeps its value; `null` for `ringtone` means the phone's ringtone, so the two differ.

## Foreground ringing

`foregroundRingingEnabled` applies to subsequent incoming calls on Android and iOS. On iOS, enabling it reports foreground calls to CallKit, which supplies the system incoming-call UI and ringtone, respecting Silent mode and Focus. The `ringtone` option is used, or the phone's default. Android uses its SDK ringtone player. Turning this off does not change background ringing, stop a call already ringing, or suppress required CallKit reports for VoIP pushes. iOS Simulator does not show CallKit calls.

The RN demo exposes **Ring while app is open** in setup and Inspector Settings. CMP demo is unchanged.

## Closing the app during a call

`endCallWhenAppClosed` is false by default: the call goes on. It covers the call the user placed or answered; a ringing call is left alone.

- **Android:** removing the app from Recents leaves the call running in the background, so reopening the app shows it. When true, the SDK hangs up instead, and the other phone sees a hang-up.
- **iOS:** swiping the app away ends it, and its call. When true, the SDK first starts a hang-up, so the other phone may hear at once instead of noticing the lost connection.

A force stop runs no code: the other phone notices the lost connection and ends the call.

## Calls

```ts
LokalCalling.addEventListener((event) => {
  switch (event.type) {
    case 'incoming_call': showRinging(event.handle, event.caller); break;
    case 'outgoing_call': break; // Ask your backend for the ring push now.
    case 'call_connected': break;
    case 'call_ended': console.log(event.reason, event.durationSeconds); break;
    case 'call_failed': console.log(event.error.code, event.error.message); break;
  }
});

const call = LokalCalling.call(await backend.createCall(peer)); // The call data, as the parsed JSON object.
call.addStateListener((state) => render(state));
await call.microphone.toggle();
await call.audio.select('SPEAKER');
await call.hangup();
```

- **Listen before you call.** Events aren't replayed.
- **`call(data)`** gives the call's handle at once. It throws `ERR_INVALID_CALL_DATA` when the SDK can't read the data, naming the bad key.
- **`currentCall()`** gives the latest call, kept after it ends. A screen that opens later (for example after Answer on Android's notification) shows the call from it. `addCurrentCallListener` hears each change.
- **Opened by the call notification (Android, with `callUrl`):** show the call the package gives you. `addOpenedForCallListener` gives the current call while it's still ongoing, never data from the link. A start by the push, before the listener existed, comes once the listener is added, so add it at startup. Never on iOS, where CallKit shows the call.

  ```ts
  useOpenedForCall((call) => showCall(call)); // In your root component. Or addOpenedForCallListener yourself.
  ```

- **`context.direction`** is `'INCOMING'` or `'OUTGOING'` for the call's whole life, so a screen opened mid-call knows which it is after the phase has moved on: whether `caller()` names the other person (incoming) or stays empty (outgoing).
- **One `CallHandle` object per call.** The events, `currentCall()` and `call()` all give the same object, so compare handles with `===`. `callId` is your backend's ID.
- **`state()` and `caller()`** give the latest values; their listeners hear every change. `state().status` is `{ type: 'ongoing', phase }`, `ended`, `failed` or `idle`.
- **Commands** (`accept`, `reject`, `hangup`, `microphone`, `audio.select`) resolve to `{ type: 'accepted' }` or `{ type: 'rejected', error }`. Accepted means the command was taken: state and events report the outcome. `audio.select` throws `ERR_UNKNOWN_AUDIO_ROUTE` for a route name that doesn't exist.
- **A finished call's handle is released** once a newer call replaces it as the current call. Its commands then return `rejected` with `INVALID_STATE`, and its state stays at its last value.

### Hooks for a call screen

React hooks over the listeners above. Each one subscribes while the component is mounted.

| Hook | Gives |
|---|---|
| `useCurrentCall()` | The latest call, as `currentCall()`, kept up to date. Null before the first call. |
| `useCallState(call)` | The call's `CallState`, live: phase, `peer`, mute, audio, hold, `connectedAtMillis`. Null without a call. It changes only when something happens, not every second. |
| `useCaller(call)` | Who is calling: the name and photo, which can change while it rings. Null without a call. |
| `useConnections()` | Every provider's login status. |
| `useCallingEvents(listener)` | Calls `listener` with each event. |
| `useLiveCallQuality()` | The numbers so far of the call in progress, as `liveCallQuality()`. Null with no call. |
| `useLiveProviderStats()` | The provider's own numbers so far of the call in progress, as `liveProviderStats()`. Null with no call. |
| `useCallSummaries(listener)` | Calls `listener` with each finished call's summary. |
| `useOpenedForCall(listener)` | Android: calls `listener(call)` when the call notification opened the app, also for the start by a push (`addOpenedForCallListener`). Use it in a component that stays mounted. |

```tsx
function CallScreen() {
  const call = useCurrentCall();
  const state = useCallState(call);
  const caller = useCaller(call);
  const [now, setNow] = useState(Date.now());
  useEffect(() => {
    if (state?.connectedAtMillis == null) return;
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, [state?.connectedAtMillis]);
  if (!call || state?.status.type !== 'ongoing') return null;
  const seconds = state.connectedAtMillis == null ? 0 : Math.max(0, Math.floor((now - state.connectedAtMillis) / 1000));
  return <Text>{caller?.name} · {state.status.phase} · {state.peer} · {seconds} s</Text>;
}
```

The call's clock runs from `connectedAtMillis` on the app's own timer. `call_ended` and `call_failed` give the final `durationSeconds`.

## A summary of each call

`LokalCalling.addCallSummaryListener` gives one summary per finished call. It waits for the call's last event first, for two seconds at most, so a summary is never held back for good. If that wait runs out, the summary comes before the event: match the two by call ID, not by their order. Send it to your analytics, to compare providers and watch call quality. A summary isn't kept for a later listener, so listen at the top level of `index.ts`.

```ts
LokalCalling.addCallSummaryListener((summary) => {
  analytics.send('call_summary', summary);
});
```

To send summaries to your backend, set an uploader in place of a listener. The SDK then keeps each summary until your backend has it, so one made with no network, or for a call that woke a closed app, isn't lost. Your uploader only makes the request.

```ts
LokalCalling.setCallSummaryUploader(async (summary) => {
  const response = await backend.postCallSummary(summary);   // your own API call
  if (response.ok) return 'sent';
  return response.status === 400 || response.status === 422 ? 'give_up' : 'try_later';
});
```

- Set it at the top level of `index.ts`. The phone remembers that the app has one, so a summary made before JS runs waits for JS to set it again.
- The SDK hands over what waits when you set it, after each call and after `connect()`. Oldest first, up to ten at once. No run starts while a call is in progress, though one that was running goes on, and a logout's last run happens even then.
- After a `'try_later'`, a throw, or no answer within thirty seconds, the run starts no further upload: the rest wait for the next one.
- An uploader call that got no answer in thirty seconds isn't stopped, and no longer counts toward the ten. Give your request its own timeout, under thirty seconds.
- A summary is dropped when it has waited seven days or been tried fifteen times, and the oldest go when more than fifty wait.
- The summary your uploader gets has at most `call_summary_max_samples` of the call's `timeline.samples`, thinned evenly when the call has more. That is 0 unless your backend's connect data sets it, and `timeline.samples_included` is then false. The listener's summary always has them.
- The same summary can come twice. Keep one per call and user on your backend.
- Take the user from the summary's `user_id`, never from who is signed in when it arrives.
- At a logout, the SDK makes one last upload run, of five seconds at most, and then removes what waits, tried or not. With many waiting, the run can end before some are handed to the uploader. A logout is `disconnect` of the only provider the user is on, or `shutdown()`. With no user connected, as right after the app starts, neither is a logout: what waits stays for the next connect. Sign your own session out after `disconnect` resolves.
- A lost summary is reported to your crash reporter as a `call_summary_lost` non-fatal, with its `reason`.
- `null` stops keeping summaries and removes the stored ones.

The summary has snake_case keys and can go to your backend as it is. The Kotlin SDK writes it (`CallSummary.toJson()`), so it is the same on Android, iOS and React Native. A value the call did not measure is null. In the JSON, a sample leaves out a key with no value instead of writing null, an event keeps what it carries in a `data` object whose keys depend on its type, and numbers with a fraction are rounded to two decimals. It starts with `schema_version` (1), `sdk_version` and `platform` (`android` or `ios`); `schema_version` goes up when a key is removed or changes its meaning.

- **The call:** `call_id`, `provider`, `user_id`, `direction`, `connected`, `duration_seconds`, `end_reason`, `ended_in`, `error`, `from_push`, and its start and end times.
- **Its timings and counts:** time to ring and to connect, how long it rang, reconnects, mutes, holds and audio route changes.
- **`quality`:** talk time, whether the other person's sound arrived, packet loss, round trip, bitrate, bytes and the network grade. Its `notes` say how a number was measured where that matters.
- **`provider_stats`:** the provider's own numbers. Their keys differ by provider: the Agora and Stream guides list them.
- **`timeline`:** the call's events, and a sample of its numbers every five seconds. The events include the unusual moments, each with its time: `HIGH_LOSS`, `HIGH_DELAY`, `POOR_NETWORK`, `NO_AUDIO_ARRIVING` and `SLOW_CONNECT`, and the event that ends each stretch. A hold on the other phone is `PEER_HELD` and `PEER_RESUMED`, and its silence is no `NO_AUDIO_ARRIVING`.

`LokalCalling.liveCallQuality()` gives the same `quality` so far, during the call, and `addLiveCallQualityListener` hears its changes. `useLiveCallQuality()` is the hook. `LokalCalling.liveProviderStats()` gives the provider's own numbers so far, what `provider_stats` will hold, with `addLiveProviderStatsListener` and `useLiveProviderStats()`. The [Calls guide](../../kmp/sdk/docs/calls.md#a-summary-of-each-call) says what each field means.

## Permissions and audio

Permissions are Lokal Core's, shared by every Lokal SDK: `LokalCore.requestPermission(permission)` takes the one step a permission needs next (the OS dialog, or a settings page), asking your callback first when you pass one, and `LokalCore.permissionState` reads without asking (`'GRANTED'`, `'DENIED'` or `'UNAVAILABLE'`), for `'MICROPHONE'`, `'NOTIFICATIONS'` and `'FULL_SCREEN'` (see `@lokal-dev/react-native-core`'s README). Ask for the microphone early, for example after login; if the app didn't, the SDK asks when the user calls or answers, and a microphone that's still off fails the call with `PERMISSION_REQUIRED`: offer it again with `LokalCore.requestPermission('MICROPHONE')`, which shows the dialog or opens the settings page, whichever is left. A microphone the app isn't set up for (`UNAVAILABLE`) fails it with `INVALID_CONFIGURATION`. Notifications and full screen (Android 14+) let calls ring in the background and over the lock screen.

| JS | What it does |
|---|---|
| `canRingInBackground` | Android: whether notifications and the SDK's "Incoming calls" channel are on. Always true on iOS. The SDK doesn't ask for notifications; ask with `LokalCore.requestPermission('NOTIFICATIONS')`. |

## Pushes

A closed or frozen app is reached only by a push from your backend. The flow is the native SDK's:

1. **The caller's app asks for the push.** On `outgoing_call`, ask your backend to send the callee the ring push. On `call_ended` or `call_failed` before `call_connected`, ask for a cancel push.
2. **The callee's app hands the push to the SDK.** The SDK connects, using your connect request provider, and the call rings.

Your app owns push registration, device-token updates and invalidation, and registration of those tokens with your backend. The backend owns FCM/APNs delivery. Neither the KMP Calling SDK nor this RN package automatically registers an FCM service or a PushKit registry. The SDK handles calling payloads passed to `handlePush`, including Android call notifications and iOS CallKit presentation and actions.

Reuse the app's existing push integration. The native examples below are consumer-app code, not extra receivers to install alongside existing ones. Native forwarding runs before JS starts; iOS VoIP pushes must take that native path.

**Android: an FCM service.** Add the forwarding call to your existing `FirebaseMessagingService`. If your app has none, put the following service in a local Expo module (see [Native code in your app](#native-code-in-your-app)), with `com.google.firebase:firebase-messaging` in its dependencies:

```kotlin
class AppMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        if (LokalCallingSdk.handlePush(message.data)) return  // A call: the SDK handles it.
        // Your app's own pushes.
    }
}
```

```xml
<!-- The module's AndroidManifest.xml -->
<application>
    <service android:name=".AppMessagingService" android:exported="false">
        <intent-filter><action android:name="com.google.firebase.MESSAGING_EVENT" /></intent-filter>
    </service>
</application>
```

When the push starts a closed app, React Native isn't running. When the SDK then needs your connect data, this package starts React Native without a screen, runs `index.ts`, and asks your function. The call rings with the SDK's notification.

**iOS: PushKit.** Your app owns the `PKPushRegistry` and its delegate. Forward calling payloads from the existing native VoIP callback directly to `LokalCallingSdk.shared.handlePush(data:)`; do not create another registry or replace the app's delegate to integrate this package. Route other calling services' VoIP payloads to their existing native handlers.

Send the ring as a VoIP push. iOS requires it to be reported to CallKit before PushKit's callback returns; the native `handlePush` does that. If your app has no PushKit integration, the following is a consumer-owned example for a local Expo module, as an app delegate subscriber:

```swift
import ExpoModulesCore
import LokalSdkKmp
import PushKit

public final class VoipPushAppDelegateSubscriber: ExpoAppDelegateSubscriber, PKPushRegistryDelegate {
  private let voip = PKPushRegistry(queue: .main)

  public func application(_ application: UIApplication,
                          didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
    voip.delegate = self
    voip.desiredPushTypes = [.voIP]
    return true
  }

  public func pushRegistry(_ registry: PKPushRegistry, didUpdate credentials: PKPushCredentials, for type: PKPushType) {
    // Send credentials.token to your backend, for example through an event of your module.
  }

  public func pushRegistry(_ registry: PKPushRegistry, didReceiveIncomingPushWith payload: PKPushPayload,
                           for type: PKPushType, completion: @escaping () -> Void) {
    let data = payload.dictionaryPayload.reduce(into: [String: String]()) { entries, entry in
      if let key = entry.key as? String, let value = entry.value as? String { entries[key] = value }
    }
    _ = LokalCallingSdk.shared.handlePush(data: data)  // Shows the call in CallKit before it returns.
    completion()
  }
}
```

For this new subscriber, list it in the consumer module's `expo-module.config.json`: `"apple": { "appDelegateSubscribers": ["VoipPushAppDelegateSubscriber"] }`. The consumer app must configure its Push Notifications capability and signing, send VoIP token updates to its backend, and remove invalidated tokens there. Its backend must send VoIP pushes through APNs. The callback above only illustrates payload forwarding; it does not implement token/backend registration. If the app already has a PushKit delegate, keep that delegate and add the forwarding there instead.

On iOS, Expo starts React Native at launch, also for a push, so your functions are set before the SDK asks. Reporting the push to CallKit stays native and must not wait for JS startup or a JS event listener.

**From JS.** `LokalCalling.handlePush(data)` takes a push's data as string entries, and returns true for a calling push. Use it when your push library hands pushes to JS, for example `@react-native-firebase/messaging`'s background handler, set at the top level of `index.ts`. That library runs it as a headless JS task, which starts React Native in a closed app. The test app checks the same mechanism (see [The test app](#the-test-app)); a real push library hasn't been tried yet. It's slower than native: the call rings only once JS has started. It can't replace PushKit on iOS: the call must reach CallKit before PushKit's callback returns.

**The push's data** is one entry: the key `lokal_calling`, and the value the push's JSON as a string. See [Waking the app with a push](https://github.com/lokal-app/lokal-calling-mobile/blob/main/kmp/sdk/docs/receiving-calls.md#waking-the-app-with-a-push) for its fields and when to send each push.

### Native code in your app

An app's own Kotlin or Swift goes in a local Expo module, under `modules/`. It sees the SDK through Core's package:

- **Android:** in the module's `build.gradle`, `implementation project(':lokal-dev-react-native-core')`.
- **iOS:** in its podspec, `s.dependency 'LokalReactNativeCore'`, plus the framework search paths. The test app's `modules/simulated-push/ios/SimulatedPush.podspec` has them. Swift then imports `LokalSdkKmp`.

The test app's `modules/simulated-push` is a working example: it hands simulated pushes to the SDK natively, on both platforms.

## How types cross to JS

| Kotlin | JS |
|---|---|
| Data classes (`CallState`, `CallingError`, …) | Plain objects, with the same camelCase fields. |
| Enums (`CallPhase`, `AudioRoute`, …) | Their names, such as `'IN_CALL'`. |
| `CallingProvider`, `CallType` | Their codes: `'agora'` or `'stream'`, and `'audio'`. |
| Sealed classes (`ConnectResult`, `CallStatus`, `CallingEvent`, …) | Objects tagged by `type`, in snake case: `'applied'`, `'ongoing'`, `'incoming_call'`. |
| Suspend functions | Promises. |
| `StateFlow`s (`connections`, `currentCall`, a call's `state`) | A getter for now, plus a listener for changes. |
| `JsonObject` (provider data, metadata) | Plain objects. |
| `toJson()` (`ProviderStatusReport`, `ConfigurableProviders`) | `providerStatusJson()` and `configurableProvidersJson()`: the same JSON, as an object. Send it to the backend. |

## Errors

- **`CallingError`** has `code`, `message` and `providerCode` (the provider's own reason, such as Agora's error number). `CallingErrorCode` lists the codes.
- **The lists can grow.** A later release of the same major version may add an error code, an end reason, an event, an audio route or a call type. Handle a value your code doesn't know: give each `switch` a `default` that does something safe.
- **Bad input throws**, with these codes: `ERR_INVALID_CALL_DATA` (`call`), `ERR_UNKNOWN_CALLING_PROVIDER` (`disconnect`) and `ERR_UNKNOWN_AUDIO_ROUTE` (`audio.select`).

## The test app

`expo-consumer/`, beside this package, uses every API. It can call through Agora or Stream. Like CMP, it generates tokens and backend documents locally in the demo app. Build-time Expo configuration reads the workspace's `local.properties` and embeds the test keys of both providers; the generated modules are ignored by Git. A standalone APK needs no backend or Metro. The keys are extractable from demo builds; production apps should get tokens from their backend. An optional device relay delivers logged ring/cancel payloads with ADB broadcasts or `simctl push`.

The demo's real FCM and PushKit consumer integrations are not configured. Its regular iOS simulator notifications do not verify VoIP wake-up or CallKit. Real iPhone CallKit/PushKit checks require consumer push setup, entitlements, an APNs backend and a physical iPhone; they remain blocked until those prerequisites are available.

```bash
cd expo-consumer && npm run push-relay -- --phone 1001=emulator-5556 --phone 1002=sim:<simulator UDID>
```

```bash
cd expo-consumer && npx expo prebuild && npx expo run:android
```

- Development builds reach Metro through `adb reverse tcp:8081 tcp:8081`. `npm run apk` builds a standalone arm64 APK with bundled JavaScript. No token-server port is needed.
- Android is user 1001, iOS 1002, by default; the app's buttons change it.
- `--js-push` sends Android pushes through JS instead, as a push library does: the test module's receiver starts a headless JS task (`SimulatedPushJsService`), and `src/push/SimulatedPush.ts` calls `LokalCalling.handlePush`. A headless task needs `android.permission.WAKE_LOCK`; push libraries declare it themselves.
- `npm test` in `expo-consumer/` checks local Agora and Stream token generation, Stream's data against the backend JSON fixture, backend scenarios, controllers, push simulation and Inspector data.

## Troubleshooting

- **Calls end `NO_ANSWER` at once on both phones.** The phones' clocks are far apart; the ring's deadline crosses as a clock time. Set both clocks right.
- **A JS change doesn't show up.** Metro started with `CI=1` doesn't watch files. Restart it.
- **`pod install` fails with "Unicode Normalization not appropriate for ASCII-8BIT".** Run `export LANG=en_US.UTF-8`, then prebuild again.
- **No SDK logs.** Set a Core logger (see `@lokal-dev/react-native-core`).
- **The call doesn't ring after a push on Android, and the log says JS isn't running.** The app has no `ReactHost`, so the package can't start React Native. Expo apps have one.

## Developing this package

From `react-native/`:

```bash
npm install
```

```bash
npm --workspace @lokal-dev/react-native-calling test
```

This builds the package, then tests the config plugin's options and edits: providers, the native version, `callUrl` and its manifest entries, and that Calling joins Core's Kotlin project. The Kotlin file, `kmp/lokal-sdk.gradle.kts`, is checked by the app's builds.

The package's own `version` is the Calling SDK version the plugin builds against: the two are released together. Core comes from npm, at the version in the test app's `package.json`.

To try a change to the Kotlin SDK in the test app, publish it to Maven Local (`./gradlew publishToMavenLocal` in `kmp/sdk/`) and keep `"useMavenLocal": true` in the test app's Core plugin options, which puts Maven Local ahead of Lokal's Maven repository for Lokal's groups.
