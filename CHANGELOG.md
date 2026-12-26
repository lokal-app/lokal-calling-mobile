# Changelog

What changed in each release of Calling and its React Native package, `@lokal-dev/react-native-calling`. The two share one version.

Versions follow [Semantic Versioning](https://semver.org). Within a major version Calling's public API only grows.

## Unreleased

1.0.0 is the first public release, in Lokal's Maven repository (`https://maven.getlokalapp.com`) under the group `com.lokalapps.sdk.calling`, and on npm as `@lokal-dev/react-native-calling`.

- Voice calls between two people, with Agora as the provider. The backend names the provider and gives the app connect data and call data; the app passes them to `connect()` and `call(callData)`.
- Stream is a second provider, `stream`, on Android and iOS and in the React Native package. An app includes it as its own module, and the backend names it as it names Agora. A Stream call has the same states, end reasons and events as an Agora call: ringing on the other phone, hold, `RECONNECTING`, messages from the backend, and ringing from a push when the app is closed. [The Stream guide](kmp/sdk/docs/stream.md) has what the backend sends and where Stream differs.
- Agora and Stream can be connected at once, so a call on either can ring. The backend picks the provider for each call, and the SDK keeps one call at a time across both. A call ID belongs to one provider: anything for it from the other is dropped.
- `LokalCallingSdk.callSummaries` sends one `CallSummary` per finished call, for the app's analytics: provider, time to ring, time to connect, reconnects, and how it ended. It also has how long the call rang, the step it ended at, mutes, holds, audio route changes, the longest reconnect, whether a push came first, and its start and end times. Its `quality` has what the provider measured (talk time, whether the other person's sound arrived, packet loss, network delay, bitrate and a network grade), and `providerStats` has the provider's own numbers as JSON. Agora and Stream both fill them. `LokalCallingSdk.liveCallQuality` holds the same numbers so far, during the call. Each measure has its `latest` value, and the quality says the network grade and who is speaking now. `CallSummary.timeline` holds the call over time: its events, and a sample of its numbers every five seconds. The quality's `notes` say how a number was measured where that matters, as when the other person's talk time is a guess from their volume.
- `providerStats` says more of how a call sounded and why. Agora's has the share of time the sound was stuck, how often sound was made up for lost sound, why sound was poor, the kind of network and its changes, the delays, the codec, and the app's CPU and memory. Stream's has its call session ID, its servers, whether the sound went through a relay, the kind of network, the share of made-up sound and the jitter. The Agora and Stream guides list every key.
- A call's timeline marks its unusual moments, each with its time and its number: high loss, high delay, a poor network, no sound arriving and a slow connect. `CallTimelineEvent.value` holds the number.
- `LokalCallingSdk.liveProviderStats` holds the provider's own numbers of the call in progress, so far. The React Native package gives them as `LokalCalling.liveProviderStats()`, `addLiveProviderStatsListener` and `useLiveProviderStats()`. `LokalCallingSdk.liveProviderStatsJson` holds them as JSON text, for Swift.
- `CallSummary.toJson()` and `CallQuality.toJson()` give them as JSON text with snake_case keys, to send to an app's analytics as they are. The React Native package gives JS the same JSON: `LokalCalling.addCallSummaryListener`, `liveCallQuality()` and `addLiveCallQualityListener`, with the hooks `useCallSummaries` and `useLiveCallQuality`.
- A call's numbers can never stop the call. A fault while reading or adding them up is reported once as a non-fatal (`call_stats_failed`, `stats_not_read`, `timeline_sample_failed` or `call_summary_failed`), and the call goes on without them.
- A phone whose clock is up to a minute wrong still rings. A ring push counts for a minute after its `expires_at`, and an Agora invitation rings while its `expires_at` is at most a minute past and two minutes ahead.
- On iOS, the `network_type` in Agora's `providerStats` takes the kind of mobile network from the phone. Agora's own reading called a 5G network `3g`.
- On iOS, a Stream login that fails gives Stream's own short message, with Stream's error code as the error's `providerCode`, as on Android.
- `call` throws when the call data isn't valid. In Kotlin a call to it compiles only in a function that opts in with `@OptIn(ThrowsInvalidBackendData::class)`, as the reminder to catch that.
- Each call is a `CallHandle`: its state, how it ended, its events, and its commands (accept, reject, hang up, mute, audio route).
- Incoming calls ring when the app is closed. The app's own push service hands the backend's push to `handlePush`; the SDK shows Android's call notification or iOS's CallKit. The SDK has no push service of its own.
- A dropped call waits for its connection to come back, showing `RECONNECTING`, for as long as the backend's settings say.
- The backend can check each accept before the call connects, and can end a call.
- `providerStatus()` says which providers the app's build has and which can't take a call, with the reason.
- What goes to the backend has the same keys from Kotlin and from React Native: the configurable providers, the provider status and a credential request. Kotlin makes all three, for the package too.
- On Android, an app can limit which activities show over the lock screen during a call, with the manifest meta-data `com.lokalapps.sdk.calling.SHOW_OVER_LOCK_SCREEN`. Before leaving the call screen for something private, it asks for an unlock with Core's `DeviceLock.requestUnlock()`, or `LokalCore.requestUnlock()` in JS.
- For Kotlin Multiplatform apps on Android and iOS, and for Expo apps through the React Native package.
- Built on Lokal Core 1.0: Calling logs through Core's logger, asks for permissions through Core and reads the current screen from it, so an app sets those up once for every Lokal SDK.

### Moving from a `0.1.0-alpha` version

The `0.1.0-alpha` versions had other names and were not public. What your backend sends and receives is the same: no key changed. An app on `0.1.0-alpha.5` changes these:

- **The React Native package** is `@lokal-dev/react-native-calling`, on npm: `npm install` needs no token or `.npmrc`. It was `@lokal-app/react-native-calling` on GitHub Packages. Change the name in `package.json`, in imports and in `app.json`'s plugins, and remove the `.npmrc` lines for the `@lokal-app` scope if nothing else uses them. Core's package changes the same way, to `@lokal-dev/react-native-core`.
- **Calling builds on Core 1.0.** It was built on Core `0.1.0-alpha.4`. Core's own changelog lists what changed there, such as its permission functions and settings saved by an alpha version not being carried over.
- **The config plugin's options are the same:** `providers`, `callUrl` and `notification`. Run prebuild again, so the plugin writes the new names.
- **`providerStatusJson()` and `configurableProvidersJson()` return an object,** not text. Remove any `JSON.parse` around them. Put the object in your request's body like any other value, so `JSON.stringify` runs once, over the whole body.
- **The error code `PERMISSION_BLOCKED` is gone.** A microphone permission the user refused, and one the phone will no longer ask for, both fail with `PERMISSION_REQUIRED`. A call only shows the system's dialog. To send the user to settings, the app calls Core's `requestPermission('MICROPHONE')`.
- **A call before `connect()` no longer fails at once.** The SDK asks the connect request provider, connects, and holds the call in `PREPARING` meanwhile. It reports the non-fatal `call_before_connect`, so still connect first.
- **Messages from your backend that arrive before JS listens are kept,** the newest 20, and given once to the first listener. They were dropped.
- **Calling's Kotlin libraries come from Lokal's Maven repository,** by version. The package no longer carries them in a `maven/` folder; Core's config plugin adds the repository to the app's build.
- **Native code of the app's own that names the SDK** changes its names: Kotlin packages `com.getlokalapp.callingsdk` to `com.lokalapps.sdk.calling`, Core's `com.getlokalapp.sdk.core` to `com.lokalapps.sdk.core`, and the Gradle project `:lokal-app-react-native-core` to `:lokal-dev-react-native-core`. The manifest meta-data for the call link is `com.lokalapps.sdk.calling.CALL_URL`; the plugin writes it.
- **In Kotlin, `LokalCallingSdk.call` takes the backend's call data,** as JSON or as text, and needs `@OptIn(ThrowsInvalidBackendData::class)`. It took a `CallRequest`, which is no longer public. A React Native app that calls from JS changes nothing.
- **The Maven group** is `com.lokalapps.sdk.calling`, and the Gradle settings plugin is `com.lokalapps.sdk.calling.settings`. They were `com.getlokalapp.callingsdk` and `com.getlokalapp.callingsdk.lokal-calling`.
- **Expo SDK 54 is the lowest supported.** iOS 15.1 and Android 7.0 (API 24) are as before.
