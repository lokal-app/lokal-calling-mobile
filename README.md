# Lokal Calling mobile

Voice calls for Lokal's apps, on Android and iOS. The app's backend decides who can call whom and names the provider; the app passes the backend's connect data to `connect()` and its call data to `call(callData)`. Calling runs the provider, rings an incoming call even when the app is closed, and reports every call in one shape whichever provider it was: its state, how it ended, and its events.

Calling has no UI of its own beyond what the phone's system shows for a ringing call: Android's call notification and iOS's CallKit. The call screen is the app's.

- [`kmp/sdk/`](kmp/sdk/README.md): the SDK, in Kotlin Multiplatform, and its Gradle plugin. Published under the Maven group `com.lokalapps.sdk.calling`.
- [`kmp/compose-consumer/`](kmp/compose-consumer/README.md): a Compose Multiplatform demo app. It uses the SDK the way an app does, from Maven by version.
- [`react-native/`](react-native/README.md): the Expo package `@lokal-dev/react-native-calling` (`lokal-calling-expo-sdk/`) and its test app (`expo-consumer/`).

Calling is built on [Lokal Core](https://github.com/lokal-app/lokal-core-mobile), which every Lokal SDK in an app shares: Calling logs through Core's logger, asks for permissions through Core, and builds into the app with Core's Gradle plugins.

## Providers

Each provider is a module of its own. An app includes the ones it uses, and the rest stay out of its build.

| Provider | The backend's `provider` | Android | iOS |
|---|---|---|---|
| Agora (RTC for audio, Signaling for call messages) | `agora` | Yes | Yes |
| Stream (Stream Video, for audio and call messages) | `stream` | Yes | Yes |

`providerStatus()` says which of the app's providers can take a call now, and lists one that can't with the reason. [Adding a provider](kmp/sdk/docs/adding-a-provider.md) has the contract a new one implements.

Calling holds no keys and calls no backend of its own. Tokens come from the app's backend: the SDK asks the app for them, and the app answers. Pushes are the app's too: its own push service receives them and hands the data to the SDK. [The backend contract](kmp/sdk/docs/backend-contract.md) lists everything a backend sends and receives.

## Use it in an app

- A Kotlin Multiplatform app: [`kmp/sdk/docs/integrating-the-sdk.md`](kmp/sdk/docs/integrating-the-sdk.md).
- An Expo (React Native) app: [`react-native/lokal-calling-expo-sdk/README.md`](react-native/lokal-calling-expo-sdk/README.md).

## Status

Calling is before 1.0. Its version is `sdkVersion` in [`kmp/sdk/gradle.properties`](kmp/sdk/gradle.properties), and the React Native package has the same one. [CHANGELOG.md](CHANGELOG.md) lists the releases.

Calling is published to Lokal's Maven repository, `https://maven.getlokalapp.com` ([how it's kept](https://github.com/lokal-app/maven)), as Core is. A Gradle project adds it in `settings.gradle.kts`, for plugins and for libraries, ahead of the public repositories:

```kotlin
pluginManagement {
    repositories {
        maven("https://maven.getlokalapp.com")
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        maven("https://maven.getlokalapp.com")
        google()
        mavenCentral()
    }
}
```

A React Native app adds nothing: Core's config plugin writes these lines.

Within a line of versions (`0.<minor>` before 1.0, the major version after), Calling's public API only grows. The API is kept in the `api/` folders, and a release that removes or changes a line of it must start a new line. The provider contract, marked `@CallingProviderApi`, is for provider modules and may change in any release. A release candidate, such as `1.0.0-rc.1`, promises nothing yet: its API can still change until `1.0.0`.

## Requirements

| | |
|---|---|
| Android | `minSdk` 24, compiled with SDK 36 |
| iOS | Lokal Core's minimum: 15.1 or newer. Calling sets none of its own. It is built for 15.1 and tested on 16.4 and later. Devices, and the simulator on Apple Silicon Macs: there is no build for the Intel simulator. |
| Kotlin | An Android or Kotlin Multiplatform app: Kotlin 2.1 or newer. |
| React Native | Expo SDK 54 or newer |
| Lokal Core | The version `lokal-core-sdk` names in [`kmp/sdk/gradle/libs.versions.toml`](kmp/sdk/gradle/libs.versions.toml), or a newer one of the same major version |
| To build this repository | JDK 17 or newer, Android SDK 36, Xcode, Node |

## Build locally

Run each block from the repository root.

The SDK's tests and API check. The iOS simulator tests need Xcode:

```sh
cd kmp/sdk
./gradlew :core:testAndroidHostTest :test-kit:testAndroidHostTest :providers:agora:testAndroidHostTest :providers:stream:testAndroidHostTest :core:iosSimulatorArm64Test :test-kit:iosSimulatorArm64Test :providers:agora:iosSimulatorArm64Test :providers:stream:iosSimulatorArm64Test :core:checkKotlinAbi :providers:agora:checkKotlinAbi :providers:stream:checkKotlinAbi
```

The React Native package's tests:

```sh
cd react-native
npm install
npm --workspace @lokal-dev/react-native-calling test
```

The demo and the test app take the SDK from Maven by version, not from `kmp/sdk/`'s sources, so they need that version: from Lokal's Maven repository once it's released, or built into Maven Local, where both look first:

```sh
cd kmp/sdk && ./gradlew publishToMavenLocal
```

```sh
cd kmp/compose-consumer
./gradlew :androidApp:assembleDebug
```

Both apps make real calls, so they need a project of your own with the provider you try: an Agora App ID and App Certificate, or a Stream API key and secret. They go in a `local.properties` at the repository root, which Git ignores. [`kmp/compose-consumer/README.md`](kmp/compose-consumer/README.md) has the details and the iOS steps, and [`react-native/expo-consumer/README.md`](react-native/expo-consumer/README.md) the test app's.

## Contributing

[CONTRIBUTING.md](CONTRIBUTING.md) says how to build, test and send a change, and how to add a provider. To report a security problem, see [SECURITY.md](SECURITY.md).

## Licence

[Apache License 2.0](LICENSE). Agora's and Stream's SDKs are not part of this repository: an app's build takes them from where each vendor publishes them, under that vendor's terms. The Agora provider's iOS libraries carry Kotlin bindings generated from Agora's headers: the names and shapes of Agora's API, with none of its code.
