# Integrating the Calling SDK

How an app takes the SDK into its build, connects, and sets it up. The other guides build on this one.

## Build integration

Calling and Core are in Lokal's Maven repository, `https://maven.getlokalapp.com`. Add it to the repositories for plugins and for libraries. Then name Calling once, in `settings.gradle.kts`, next to Core's settings plugin. Modules apply only Core's plugins; the `calling { }` block appears inside `lokalSdkHost { }` because that settings line put Calling on the settings classpath.

```kotlin
// settings.gradle.kts
pluginManagement {
    repositories {
        maven("https://maven.getlokalapp.com")
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("com.lokalapps.sdk.core.settings") version "1.0.0-rc.9"
    id("com.lokalapps.sdk.calling.settings") version "1.0.0-rc.2"
}
dependencyResolutionManagement {
    repositories {
        maven("https://maven.getlokalapp.com")
        google()
        mavenCentral()
    }
}

// the shared KMP module
plugins {
    id("com.lokalapps.sdk.core.host") version "1.0.0-rc.9"
}
lokalSdkHost {
    calling { providers = listOf(com.lokalapps.sdk.calling.host.LokalCallingProvider.AGORA) }
    ios {
        xcFrameworkName = "YourHostFramework"
        xcodeProject = "../iosApp/App.xcodeproj"
        infoPlist = "../iosApp/Info.plist"
        minimumVersion = "17.2"
    }
}
```

**Info.plist.** When `infoPlist` is set, the build adds what Calling needs to that file: `audio` and `voip` in `UIBackgroundModes` (CallKit shows the app's calls only with `voip`), and a default `NSMicrophoneUsageDescription` if the app has none. It only adds; it never changes or removes the app's own values. Without `infoPlist`, add both by hand. If another SDK adds a different microphone description and the app has none, the build fails and names both SDKs. Write your own to settle it.

**Android App Startup.** Calling, its providers and Lokal Core start through AndroidX App Startup's `InitializationProvider`. Keep that provider in your manifest. Removed (`tools:node="remove"`), calls ring with no notification or sound, a call loses its microphone once the app leaves the screen, and the SDK reports `core_startup_hook_missing` with `check = ringing` the first time a call rings. To stop another library starting there, remove only its `<meta-data>` entry from the provider.

The build-time provider selection includes the required artifacts; it is separate from runtime routing of backend requests. Calling contributors declare Maven dependencies, Apple exports and Agora SPM packages. Lokal Core SDK applies those contributions and own umbrella generation, XCFramework staging, Xcode integration and prebuild tasks. Register an XCFramework matching the configured host name. Bootstrap with `lokalStageKotlinXCFrameworkDebug` before first Xcode resolution. XcodeGen/Tuist hosts can omit `xcodeProject` and include the generated package through their project specification.

`sdkVersion` controls runtime/plugin publications; the root Core producer convention supplies the compatible runtime version automatically; version catalogs own toolchain and vendor pins. `com.lokalapps.sdk.core:producer-tools` supplies native framework downloads. Agora retains the download URLs and cinterop wiring; no local buildSrc copy is needed. The fetches carry no checksum pin: the archives only feed cinterop's headers, each fetch logs its SHA-256, and the app's SwiftPM verifies the Agora binaries it links. Vendor archives support producer compilation, while SPM provides native libraries to the host app.

```sh
./gradlew validateLokalProducer :core:testAndroidHostTest :test-kit:testAndroidHostTest :providers:agora:testAndroidHostTest
./gradlew publishToMavenLocal
```

An app needs Maven Local in its repositories only to try a build of the SDK that isn't released. Put it before Lokal's repository: Gradle uses the first one that has the version. Published Kotlin metadata uses baseline 2.1 (`published-kotlin-baseline`, also the `kotlin-stdlib` the artifacts request) with producer Kotlin 2.4.10, so Expo/React Native apps on Kotlin 2.1.20 can read the Android classes. The SDK builds for Android and iOS only, and runs on Android 7.0 (API 24) and later. Shared tests run on the computer as Android unit tests. Tests cover core routing, connecting and credentials, the shared provider contract, Agora backend decoding, cancellation, protocol and native lifecycle behavior. Logging is supplied by Lokal Core SDK; Payment uses the same implementation through its compatibility adapter.

## How the app uses the SDK

1. **Register:** nothing to do. Adding a provider dependency registers it at app start.
2. **Data:** at app start, set `LokalCallingSdk.setConnectRequestProvider { ... }`, which fetches your backend's connect data, and `LokalCallingSdk.setCredentialProvider { ... }`, which providers call when they need a fresh token.
3. **Connect:** call `LokalCallingSdk.connect()` after login, when the app opens, and before each call. When every provider the latest connect data listed is already connected, it returns at once; otherwise it asks for the backend's latest data and applies it. The user can now make and receive calls.
4. **Observe:** collect `LokalCallingSdk.events`, `currentCall` and `connections`. Start before the first call: events aren't replayed.
5. **Call:** pass the backend's call data to `LokalCallingSdk.call(...)`, and control the returned `CallHandle`.

Your backend picks the providers. The app passes its answers on as they are; it never names a provider. Connect data and credentials go through `ConnectRequest.fromJson` and `CredentialAnswer.fromJson`, which read them into the SDK's types. Those types have no public constructors, so the parsers are the only way to make them. Call data goes straight to `LokalCallingSdk.call`, which reads it.

```kotlin
LokalCallingSdk.setCredentialProvider { request ->
    // request.toJson() is {"provider": ..., "data": ...}: which provider asks, and what it needs.
    // Your backend's JSON, as text or a JsonObject.
    CredentialAnswer.fromJson(myBackend.callingCredentials(request.toJson()))
}

LokalCallingSdk.setConnectRequestProvider { providers ->
    // Tell the backend which providers this app includes. It answers with their connect data, or null when logged out.
    myBackend.callingConnectData(providers.toJson())?.let { ConnectRequest.fromJson(it) }
}

val result = LokalCallingSdk.connect() // ConnectResult.Applied: each provider's outcome

// The backend's JSON, as text or a JsonElement.
val call = try { LokalCallingSdk.call(myBackend.createCall(peer)) }
    catch (e: InvalidBackendDataException) { return showError(e.message) } // names the bad key; no call started
```

`call` throws when the call data can't be read, so Kotlin makes its caller say it knows: add `@OptIn(ThrowsInvalidBackendData::class)` to the function that calls it, next to the `try`. Without that the call doesn't compile. Swift apps call `try LokalCallingSdk.shared.call(callDataJson:)` with the JSON text.

**What the backend sends.** Connect data has calling settings for every provider, and lists every provider the user should be on:

```json
{ "settings": { "incoming_call_ring_timeout_millis": 30000, "call_reconnect_timeout_millis": 30000 },
  "providers": [ { "provider": "agora", "provider_data": { "app_id": "…", "user_id": 1001, "rtm_token": "…" } } ] }
```

Call data names one provider:

```json
{ "call_id": "c-789", "provider": "agora", "call_type": "audio", "push_wakes_callee": true,
  "title": "Asha", "image_url": "https://cdn.example.com/asha.png",
  "provider_data": { "peer_id": 1002, "channel_name": "room-42" }, "metadata": { "caller_name": "Asha" } }
```

- `settings` and each key are optional. Omitted keys use the defaults below. Values must be positive whole milliseconds; the ring limit is 60000. A ring push's `expires_at` should match the ring deadline.

| JSON setting | Kotlin property | Default (ms) |
|---|---|---:|
| `incoming_call_ring_timeout_millis` | `incomingCallRingTimeoutMillis` | 30000 |
| `call_reconnect_timeout_millis` | `callReconnectTimeoutMillis` | 30000 |
| `disconnect_detection_timeout_millis` | `disconnectDetectionTimeoutMillis` | 10000 |
| `provider_connection_timeout_millis` | `providerConnectionTimeoutMillis` | 15000 |
| `call_media_connection_timeout_millis` | `callMediaConnectionTimeoutMillis` | 20000 |
| `credential_request_timeout_millis` | `credentialRequestTimeoutMillis` | 10000 |
| `call_step_timeout_millis` | `callStepTimeoutMillis` | 10000 |

One setting isn't a time: `call_step_mode` (`callStepMode`) is `"parallel"`, the default, or `"sequential"`. It says whether an accept waits for your accept check (see [Checking the accept with your backend](backend-contract.md#checking-the-accept-with-your-backend)). Any other value is refused.

One is a switch: `android_telecom_enabled` (`androidTelecomEnabled`), true by default. On Android 8 and newer, the SDK registers each call with Android's Telecom, so a headset, a watch or a car can answer and end it, and Android holds it for a mobile call. Send `false` to turn that off, for a phone or a release where Telecom misbehaves. Calls then work as they did before. iOS ignores it.

Another is a count: `call_summary_max_samples` (`callSummaryMaxSamples`), 0 by default. It is the most `timeline.samples` a call's summary keeps when the SDK stores it for your call summary uploader (see [Sending them to your backend](calls.md#a-summary-of-each-call)). With 0 it keeps none. A call with more samples than this is thinned evenly, keeping its first and its last. A call measures up to 720, about 165 KB, so 720 keeps them all; 60 is about 14 KB. Anything but a whole number, 0 or above, is refused.

Ring timeout ends an unanswered call with `NO_ANSWER`. Reconnect timeout is the overall recovery window before `CONNECTION_LOST`; peer detection time counts toward that window. Detection requests an interval from the provider, so it is not an exact callback deadline. Keep it shorter than the reconnect window to allow useful recovery time after detection. Provider connection limits sign-in, media connection limits the wait for audio after acceptance, credential request limits token fetches and renewals, and call step limits the wait for your accept check (see [Checking the accept with your backend](backend-contract.md#checking-the-accept-with-your-backend)).

Settings reach the SDK only through the connect data. New settings for the same user apply without signing in again. Operations already waiting keep their deadlines; subsequent operations use the new values. Native disconnect detection is captured when joining audio and changes on the next call. The legacy ring and reconnect key/property names have been replaced, without aliases. Both peers should receive consistent settings from the backend.

- `call_type` is optional and `audio` by default, the only type this SDK makes. It's there so video can be added later without changing the format: `call` refuses a type this SDK doesn't make, such as `video`.
- `title` and `image_url` are optional: how the other phone shows you while it rings (`image_url` must be https). They only show the caller, so a bad one never stops the call: a `title` that isn't text, or an `image_url` that isn't an https link, is left out and reported as a non-fatal (`ignored_caller_data`), and the name and photo fall back. The SDK sends them with the invitation. The ring push's own `title` and `image_url` come first, so a backend that pushes can leave these out.
- `push_wakes_callee` is optional and true by default: your backend wakes the callee's app with a push, so if they can't be reached at first, the call keeps ringing. Send `false` when it won't, for example when the callee has no push token: the call then ends `UNREACHABLE` at once instead of ringing for nothing.

- `provider_data` is the provider's own data: see [Agora](agora.md#agora).
- `call_id` is your backend's ID for the call, fresh for every attempt.
- `metadata` is optional and free-form. It goes with the invitation, so the other phone sees it too. It isn't verified, so never put secrets in it, and keep it small.
- **Parsing:** `ConnectRequest.fromJson` and `LokalCallingSdk.call` take the JSON as text (as Swift passes it) or as a `JsonElement`. They throw `InvalidBackendDataException` naming the bad key, for example `providers[0].provider_data must be an object`. Unknown extra keys are ignored.
- **Unknown providers:** in connect data, a provider code this SDK doesn't know (one added to the backend before the app updated) is skipped and listed in `unknownProviders`. In call data it's an error.

The SDK never makes backend requests itself, and never mints tokens.

## Connecting

`connect()` asks your `ConnectRequestProvider` for the backend's latest connect data, handing it the providers this app includes (see [Provider availability](backend-contract.md#provider-availability)), and applies the data, in parallel. The data is the full set of providers the user should be on, so your backend decides which ones connect:

| Provider | What `connect()` does | Outcome |
| --- | --- | --- |
| Listed, not connected | Connects it with its data. | `Online`, or `Failed(error)` |
| Listed, already connected | Gives it the new data. The same data changes nothing. For the same user and App ID, a new login token, `server_id` or settings apply in place, so the user stays online. Another user or App ID signs in again. | `Online`, or `Failed(error)` |
| Connected, not listed | Disconnects it. | `Offline` |
| Any change during a call on it | Waits, and applies when the call ends. The call goes on. A new login token alone applies at once. | `AfterCall` |

- It returns `ConnectResult.Applied` with one `ProviderOutcome` for each provider the data lists, and each connected one it no longer lists. It returns once every change is done, except those waiting for a call.
- If there's no data (no provider set, it returned null, or it threw), it returns `ConnectResult.NoData(error)` and nothing changes. Your provider has 30 s to answer: after that the SDK stops waiting, `connect` returns `NoData` with `TIMEOUT`, the SDK's own connects try again later, and a late answer is dropped. So does data that arrives after your app called `disconnect` or `shutdown()` (`INVALID_STATE`): applying it would sign a logged-out user back in. If `ConnectRequest.fromJson` threw inside your provider, the error is `INVALID_CONFIGURATION` with the parser's message; the SDK's own connects try again later. A logged-out user or a backend error never disconnects anyone; use `disconnect(provider)` or `shutdown()` for that. An empty list is different: the backend says "no providers", and every connected one is disconnected.
- `Applied.unknownProviders` lists provider codes this SDK doesn't know; they were skipped. A provider whose module is not included fails with `UNSUPPORTED_PROVIDER`.
- A provider is not ready until it connects. A call made while it's `CONNECTING` or `RECONNECTING` waits for it, in `PREPARING`, for up to 15 s. So does a call to a provider that dropped for good, if the latest connect data lists it: the SDK connects it again at once, as for a ring push. And so does a call made before your app connected at all, if a connect request provider is set: the SDK asks it for data and connects for the call, and reports the missing `connect()` as unexpected (`call_before_connect`). The first call is slower that way, so still call `connect()` once the user is signed in. A call to a provider the latest connect data doesn't list asks your connect request provider for fresh data, once: your backend's call data names the provider, so its connect data may list it by now. If the fresh data lists it, the SDK connects and the call goes on; if not, the call fails and the SDK reports `call_provider_not_in_connect_data` as unexpected. The fresh data is applied whole, as any connect data is. Otherwise, or if it doesn't connect in time, the call fails with `PROVIDER_UNAVAILABLE` and `providerCode = "not_connected"`. A call doesn't wait for a provider your app disconnected or one signed in on another device, and not after `shutdown()` or without a connect request provider.
- Calling `connect()` again is safe, for example whenever the user comes back to the app or is about to call. When every provider the latest connect data listed is `CONNECTED`, it returns `Applied` at once, each `Online`, without asking your backend. Otherwise it fetches fresh data. `connect(forceFetchConfig = true)` always fetches: use it when you know the backend's settings or providers changed. It trusts `CONNECTED`, which can be stale for a moment after the OS froze the app; a call made then waits for the reconnect, as above. If Agora is reconnecting by itself with the same data, it waits for that (up to the connection timeout) instead of logging in again; if Agora is still reconnecting then, the outcome is `Failed(TIMEOUT)` and Agora keeps trying.
- The SDK's own connects (for a ring push, or after a drop) apply the latest data the same way, except to a provider your app disconnected: only your app's `connect()` brings that one back.
- **At logout,** call `disconnect(provider)` for each provider in `connections`, or `shutdown()` to also release the native SDKs. A `connect()` still waiting for your backend then applies nothing. Returning null from your `ConnectRequestProvider` alone changes nothing: the user stays signed in. A call in progress ends `LOCAL_HANGUP` after `disconnect`, and `DISPOSED` after `shutdown()`. Either way the other phone gets the END and ends `REMOTE_HANGUP`. After that, the SDK doesn't connect the provider by itself, also not for a ring push, until your app calls `connect()`.

**`shutdown()`** closes every provider and returns at once; the native SDKs are released in the background.
- Calls end `DISPOSED`, including those still being set up. The other phone gets END and ends `REMOTE_HANGUP`.
- Every provider shows `CLOSED` in `connections`.
- The SDK stops connecting by itself: not after a drop, and not for a ring push (iOS ends the pushed CallKit call at once; Android shows nothing). Connect data still coming for a `connect()` is dropped.
- Registration stays, and so do your connect request and credential providers. A later `connect()` works; it waits for the release first.
- Use `disconnect` to sign out but keep the native SDKs ready for the next sign-in. Use `shutdown()` to free them too. Never call it when a screen closes.

`LokalCallingSdk.connections` is a `StateFlow<Map<CallingProvider, ProviderConnection>>`. Every registered provider appears straight away as `DISCONNECTED`. Each `ProviderConnection` has a `state` (`DISCONNECTED`, `CONNECTING`, `CONNECTED`, `RECONNECTING`, `CLOSED`) and an `error` saying why it dropped or failed. `CONNECTED` means signed in, not reachable: while the OS keeps the app frozen in the background, it can still show `CONNECTED` but can't receive calls (see [Background](receiving-calls.md#background)). `error` is only set while not connected, and a failed call never sets it. Connection and call lifecycles are independent.

**When the connection fails with `CREDENTIAL_FAILURE`,** the login token was wrong or has expired. Call `connect()` again, which fetches fresh data. Agora's own code stays in `providerCode`.

**When the connection fails with `SIGNED_IN_ELSEWHERE`,** the same user signed in on another device. Don't call `connect` again by yourself: that signs the other device out, and the two can keep pushing each other off. Tell the user, and connect again only when they ask.

## Credentials

Every calling provider needs tokens, so credentials go through one core callback. When a provider needs a token, core calls the app's `CallingCredentialProvider` with a `CredentialRequest(provider, data)`. The app sends `request.toJson()` to its backend as it is, `{"provider": "agora", "data": {...}}`, and returns the backend's JSON, read with `CredentialAnswer.fromJson` (text or a `JsonElement`; it must be an object). Core hands that JSON back to the provider that asked. From Swift, pass the text: Swift can't build a nested `JsonObject`.

If no credential provider is set, or it throws, the provider gets no answer and a log explains why. Each provider decides what to do then, and applies its own timeout.

## App options

The app's own choices for calls are `CallingOptions`: whether calls start on the speaker, ring while the app is open, which ringtone they play, and whether closing the app ends the call. Read them from `LokalCallingSdk.options`; change them with `configure`:

```kotlin
// At startup, for example in your Application class:
LokalCallingSdk.configure {
    startOnSpeaker = true
    endCallWhenAppClosed = true
}
// When the user picks a ringtone: the other options keep their values.
LokalCallingSdk.configure { ringtone = picked }
// Back to the phone's ringtone.
LokalCallingSdk.configure { ringtone = null }
```

| Option | Default | What it does |
| --- | --- | --- |
| `startOnSpeaker` | `false` | Calls start on the speaker instead of the earpiece (see [Speaker or earpiece](calls.md#speaker-or-earpiece)). |
| `foregroundRingingEnabled` | `true` | The SDK rings while the app is in front (see [Receiving calls](receiving-calls.md#receiving-calls)). |
| `ringtone` | `null`, the phone's | The sound a ringing call plays: a sound URI on Android, a sound file's name in the bundle on iOS (see [Receiving calls](receiving-calls.md#receiving-calls)). Blank counts as `null`. |
| `endCallWhenAppClosed` | `false` | Closing the app hangs up the call the user placed or answered (see [Background](receiving-calls.md#background)). |
| `showHangUpInNotification` | `true` | Android: the call in progress notification has a Hang up button (see [Background](receiving-calls.md#background)). |
| `callKitIconName` | `null`, none | iOS: an image in the app's bundle or asset catalog that CallKit's screen shows as the button that opens your app: a single-color template, 40 by 40 points (see [Receiving calls](receiving-calls.md#receiving-calls)). |
| `showCallsInRecents` | `false` | iOS: calls appear in the Phone app's Recents. Tapping one opens your app with a start-call user activity, which the SDK doesn't handle. |

- **Each option not set keeps its current value:** `configure`'s block starts from the current options. So `configure { ringtone = picked }` changes only the ringtone.
- **The SDK saves them** (through Lokal Core's `SdkSettings`), so a call that wakes a closed app uses them too. Until the app changes one, the defaults apply.
- `options` is a snapshot: a `CallingOptions` that doesn't change. `configure` is the only way to change the options.
- **From Swift:** `LokalCallingSdk.shared.configure { $0.ringtone = "ring.caf" }`.

## Permissions

Your app asks for permissions through Lokal Core's `Permissions`, which every Lokal SDK shares, for `Permission.Microphone`, `Permission.Notifications` and `Permission.FullScreen`.

- **`Permissions.state(permission)`** returns a `PermissionState` without asking: `GRANTED`, `DENIED` (off, and the user can turn it on) or `UNAVAILABLE` (the app isn't set up for it: a fix in the app's build).
- **`Permissions.request(permission)`** takes the one step the permission needs next, the OS dialog or a settings page, and returns the state afterwards. Call it after the user chose to, such as with a tap. It never takes more than one step, so a permission that needs more takes one per call.
- **`Permissions.request(permission) { step -> … }`** asks your app first: Core hands your lambda the step it's about to take, a `PermissionStep.ShowDialog` or a `PermissionStep.OpenSettings` with its `setting`, and takes it only when you answer `true`. The setting is typed by the permission: always `AppSettings` for the microphone and notifications, and a `FullScreenSetting` for full screen. Show your own education there.

One dialog or page shows at a time for every SDK and the app. See [Lokal Core](https://github.com/lokal-app/lokal-core-mobile) for the steps and each platform's details.

```kotlin
val state = Permissions.request(Permission.Microphone) { step ->
    showEducation(step)   // your screen: why calls need it, and what to turn on; true when the user taps Continue
}
if (state == PermissionState.UNAVAILABLE) hideCalling()   // the app's build is missing the microphone's setup
```

Calling needs the microphone for every call. Notifications and full screen let a call ring in the background; see [Receiving calls](receiving-calls.md#receiving-calls).

On iOS, Core's microphone code is in its `core-permissions-microphone` module, which Calling brings (App Store Connect asks every app containing the microphone's API for `NSMicrophoneUsageDescription`, so Core leaves it out of apps without Calling). With Core's host plugin, the app's generated `LokalCoreModules.install()` installs it; React Native apps get that call at launch from Core. Call it at startup in a Compose Multiplatform app. Without the host plugin, Calling installs it as soon as anything touches `LokalCallingSdk`; to ask Core for the microphone earlier, call `MicrophonePermission.install()` (`com.lokalapps.sdk.core.permissions.microphone`) first. Until it's installed, Core says `UNAVAILABLE`.

- **Ask early,** for example after login, so calls don't have to ask.
- **If the app didn't, calls ask.** When the user calls or answers without the microphone, the SDK asks Core first: an outgoing call stays `PREPARING` and an incoming one keeps ringing while the prompt shows. That case is reported as a non-fatal (`microphone_not_ready`, with `command`, `provider` and `call_id`), since the app should have settled it earlier. An `UNAVAILABLE` microphone isn't: Lokal Core reports it as `permission_unavailable`, with what the app's build lacks.
- **If the microphone stays off,** the call fails with `PERMISSION_REQUIRED`: the user refused the prompt, or the OS won't ask any more, in which case no prompt shows. A call never opens a settings page itself, so offer it with `Permissions.request(Permission.Microphone)`, which shows the dialog or opens the settings page, whichever is left. **If the app isn't set up for it** (`UNAVAILABLE`), it fails with `INVALID_CONFIGURATION`, with no prompt. For an incoming call, `accept()` returns that error too, and the caller sees the call declined.
- **Connecting doesn't need the microphone,** so a user without it can still receive calls and is asked when answering.
- **iOS** asks only once: after a refusal, only the settings page is left. The app's Info.plist needs `NSMicrophoneUsageDescription`; iOS ends the app if it asks without one. The SDK adds a default ("The microphone is used for voice calls.") at build time when the app has none. Add your own to use your app's wording; yours always wins.
- **Android** asks from a see-through screen of Lokal Core's, over your app's current screen, and only while the app is in front. Android stops asking after the user refuses twice; Core finds that out at the prompt and remembers it, and the next step is then the settings page. If Core's startup hook didn't run, the SDK can't check, lets calls go ahead, and reports `core_startup_hook_missing`.

## Logging and Core runtime

Calling adopts `com.lokalapps.sdk.core.producer:1.0.0-rc.9` once at the root. Core automatically adds its **full `core-runtime` bundle** as a commonMain API dependency to Calling core and all provider modules, generates reusable SDK metadata, and instruments direct Core Log calls. There is no manually maintained Core runtime dependency in Calling modules. The producer toolchain is Core's: Kotlin 2.4.10, Gradle 9.6.1 and AGP 9.2.1, with the KMP Android library plugin (`com.android.kotlin.multiplatform.library`), so a module's Android unit tests live in `src/androidHostTest` and run with `testAndroidHostTest`. Core's convention also gives every module `kotlin("test")` and Core's test kit on `commonTest`, and the generated `SdkInfo.version` is the module version the status reports carry.

Calling sets `sdkNickname=LokalCallingSDK` in SDK `gradle.properties`, so its log lines start with `[LokalCallingSDK] `. Without that line the nickname would default to `calling`, derived from `com.lokalapps.sdk.calling`. Set `lokalLogging { identifierEnabled.set(false) }` in the root to omit the prefix, or configure `LokalLoggingExtension` in one module for a module-specific override. Metadata remains available as `com.lokalapps.sdk.calling.metadata.m_core.SdkInfo` and `com.lokalapps.sdk.calling.metadata.m_providers.m_agora.SdkInfo`.

Consumers need no producer/compiler plugin and no separate Core dependency. Through Core's host plugin, Calling adds and exports every Core runtime module, including identity and logging. Register the consumer implementation once:

```kotlin
import com.lokalapps.sdk.core.logging.Log
import com.lokalapps.sdk.core.logging.LokalLogger

class AppLogger : LokalLogger {
    override fun d(tag: String?, forceLog: Boolean, message: () -> String) { println(message()) }
    override fun i(tag: String?, forceLog: Boolean, message: () -> String) { println(message()) }
    override fun w(tag: String?, forceLog: Boolean, message: () -> String) { println(message()) }
    override fun e(throwable: Throwable?, tag: String?, forceLog: Boolean, message: () -> String) {
        println(message())
        throwable?.printStackTrace()
    }
    override fun nonFatal(throwable: Throwable, extras: Map<String, String>, message: () -> String) {
        println(message())
        throwable.printStackTrace()
    }
}

Log.setLogger(AppLogger()) // Messages already include the SDK prefix when enabled.
```

Messages are lazy and silent before registration. SDK code imports Core Log directly; the compiler inserts identity without runtime caller inspection. Calling diagnostics receive `[LokalCallingSDK] ` and **hide nothing**: call IDs, connect and call data, tokens, metadata, credential requests and answers, and every Agora message sent or received are logged in full. Lifecycle steps are `i`, refusals and failures `w`, thrown exceptions `e`, and messages, commands and credential traffic `d`. Choose what your logger keeps and where it sends it.

**Non-fatals.** Anything that shouldn't happen goes to `nonFatal`, so your logger can send it to your crash reporter, such as Crashlytics. Expected trouble, such as a network drop, a refused permission or an offline callee, stays an ordinary log line. Each non-fatal has the log message, an exception (the one thrown, or one describing the situation), and keys to debug it with:

- `event`: a stable snake_case name, for grouping and filtering.
- `provider` and `call_id` where they apply, and the details: the command, the step, error codes, and the data involved, in full (backend data, push data, token requests and answers, messages from the other phone).

| Group | Events |
| --- | --- |
| A provider or app callback threw | `provider_command_threw`, `provider_call_command_threw`, `provider_start_call_threw`, `provider_reject_threw`, `provider_busy_reject_threw`, `provider_ringing_threw`, `provider_receive_push_threw`, `provider_readiness_threw`, `provider_start_on_speaker_threw`, `provider_dispose_threw`, `provider_refused_to_end_call`, `caller_name_threw`, `call_setup_threw`, `operation_threw`, `cleanup_failed` |
| Backend data the SDK can't use | `unreadable_connect_data`, `invalid_connect_data`, `invalid_call_data`, `ignored_caller_data` (a `title` or `image_url` left out), `unreadable_call_push`, `ring_push_expired` (a late push or a wrong clock), `unreadable_push_provider_data`, `push_provider_not_registered`, `push_provider_not_in_connect_data`, `unreadable_token_answer`, `token_answer_without_token`, `token_refused`, `caller_image_not_https`, `unknown_provider_in_connect_data` (a provider code this SDK doesn't know), `unknown_cancel_reason` (the call still ends `CANCELLED`) |
| The other phone | `unreadable_call_message`, `unsupported_call_type`, `invitation_out_of_time` (clocks apart, or a very late message), `reply_from_stranger` |
| Your backend's messages | `unreadable_server_message`, `ignored_server_message` (an action other than `end`) |
| App setup | `no_credential_provider`, `no_connect_request_provider`, `second_provider_instance`, `core_startup_hook_missing` (Core's startup didn't run; `check` says what then can't work: `ringing`, `background_ringing` or `microphone`), `call_url_invalid` (the app's call deep link isn't a URL like `myapp://call`; the launch screen opens instead), `call_url_unhandled` (no activity of the app opens the call deep link) |
| App setup or flow | `call_before_connect` (the app called before it connected), `call_provider_not_in_connect_data`, `microphone_not_ready` (a call or answer had to ask for the microphone; an unavailable one is Core's `permission_unavailable`), `ring_blocked` (a call couldn't ring: notifications or the channel off), `ring_without_full_screen` (a call rang with the screen dark), `lock_screen_not_limited` (more than one activity showed over the lock screen during calls, and none is marked), `call_screen_not_marked` (the call link opens an activity that isn't marked while others are, so a locked phone doesn't show the call) |
| The platform or Agora | `incoming_alert_failed`, `ring_outlived_process` (a call notification left by a process that ended while it rang; removed when the app starts again), `push_alert_failed`, `ringtone_failed`, `ring_silencer_failed` (the power and volume keys can't silence the ring), `lock_screen_failed`, `callkit_icon_failed`, `background_service_failed`, `background_audio_failed`, `callkit_report_failed` (not Do Not Disturb or a blocked caller), `callkit_reset`, `telecom_add_failed` (Android's Telecom didn't take a call; the call goes on without it), `telecom_unmute_failed` (the phone's microphone couldn't be opened after a headset's mute), `signaling_start_failed`, `signaling_release_failed`, `unknown_signaling_state`, `audio_start_failed`, `audio_route_refused`, `audio_devices_watch_failed`, `microphone_on_rejected` and `microphone_off_rejected` (Agora refused to turn the microphone on or off), `microphone_failed_after_resume` (the microphone failed right after a call resumed from a phone call without Agora's word that it was back; the call ended), `microphone_hold_stuck` (a call stayed on hold for its microphone alone for eight seconds; seen on iPhones after a swap back from a held mobile call), `callkit_start_failed` (CallKit refused an outgoing call, which goes on without it), `outgoing_alert_failed`, `join_settings_refused`, `parameter_refused`, `engine_release_late`, `callkit_action_timed_out`, `background_audio_no_microphone`, `pending_pushes_dropped`, `agora_audio_error` (an audio error the SDK doesn't end calls for; once per code per app run) |

Error tags and other arguments are preserved; logger callback exceptions do not abort operations.

`Log.setLogger(null)` clears the shared logger for every SDK using Core Log. On iOS, SDKs must be linked through one umbrella framework to share this state; separate Kotlin frameworks can contain separate Core copies.
