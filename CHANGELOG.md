# Changelog

What changed in each release of Calling and its React Native package, `@lokal-dev/react-native-calling`. The two share one version.

Versions follow [Semantic Versioning](https://semver.org). Within a major version Calling's public API only grows.

## Unreleased

1.0.0 is the first public release, in Lokal's Maven repository (`https://maven.getlokalapp.com`) under the group `com.lokalapps.sdk.calling`, and on npm as `@lokal-dev/react-native-calling`.

- Voice calls between two people, with Agora as the provider. The backend names the provider and gives the app connect data and call data; the app passes them to `connect()` and `call(callData)`.
- Stream is a second provider, `stream`, on Android and iOS and in the React Native package. An app includes it as its own module, and the backend names it as it names Agora. A Stream call has the same states, end reasons and events as an Agora call: ringing on the other phone, hold, `RECONNECTING`, messages from the backend, and ringing from a push when the app is closed. [The Stream guide](kmp/sdk/docs/stream.md) has what the backend sends and where Stream differs.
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
