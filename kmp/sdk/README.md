# The Calling SDK

The Kotlin Multiplatform SDK, for Android and iOS, version `1.0.0-rc.2`. Its entry point is `LokalCallingSdk`, in the package `com.lokalapps.sdk.calling`. It has no UI of its own. Your backend decides which provider a call uses and returns that provider's JSON; the app passes the JSON to the SDK without reading it.

To use it in an app, start with [`docs/integrating-the-sdk.md`](docs/integrating-the-sdk.md). This page is for working on the SDK itself.

## The guides

| Guide | What it covers |
|---|---|
| [`integrating-the-sdk.md`](docs/integrating-the-sdk.md) | Taking the SDK into an app's build, connecting, credentials, app options, permissions, logging. |
| [`calls.md`](docs/calls.md) | Making a call, call state and events, speaker or earpiece, where the sound plays, errors. |
| [`receiving-calls.md`](docs/receiving-calls.md) | Incoming calls, waking the app with a push, the lock screen, the background. |
| [`backend-contract.md`](docs/backend-contract.md) | What your backend and the SDK exchange: the accept check, messages from the backend, provider availability, and the JSON your backend receives. |
| [`agora.md`](docs/agora.md) | The Agora provider: its data, tokens and limits. |
| [`stream.md`](docs/stream.md) | The Stream provider: the ring time to set in Stream. |
| [`adding-a-provider.md`](docs/adding-a-provider.md) | The contract a provider implements, and where the code lives. |

## What's here

| Folder | What it is |
|---|---|
| `core/` | The public API and the runtime every provider shares: `LokalCallingSdk`, calls, call state, ringing, pushes. Published as `com.lokalapps.sdk.calling:core`. |
| `providers/agora/` | The Agora provider, published as `com.lokalapps.sdk.calling:agora`. Its `host-contributor` module adds what Agora needs to the app's build. |
| `gradle-plugins/` | Calling's settings plugin, `com.lokalapps.sdk.calling.settings`, and the interfaces a provider's `host-contributor` implements. |
| `test-kit/` | A fake provider and the contract tests every provider runs. Not published. |
| `docs/` | The guides above. |

The modules are plain Kotlin Multiplatform. None of them depends on Compose, so an app with any UI can use them.

## Build and test

From this folder. The iOS targets need a Mac with Xcode.

```sh
./gradlew :core:testAndroidHostTest :test-kit:testAndroidHostTest :providers:agora:testAndroidHostTest :core:iosSimulatorArm64Test :test-kit:iosSimulatorArm64Test :providers:agora:iosSimulatorArm64Test :core:checkKotlinAbi :providers:agora:checkKotlinAbi validateLokalProducer --continue
```

The tests run on the Android host and on the iOS simulator. `checkKotlinAbi` checks the public API against the `api/` files, below.

The Agora tests run on iOS with Agora weakly linked: they use fake transports, so Agora's frameworks aren't needed. One test, which drives the public SDK object, ends early on iOS: Agora creates that object at startup on the real main queue, which a test can't run.

## The public API

`core` and `providers/agora` each keep their public API in two files, one per platform: `api/<module>.klib.api` and `api/android/<module>.api`. `checkKotlinAbi` fails when the code and the files differ. After a change you mean, rewrite them and commit the result:

```sh
./gradlew updateKotlinAbi
```

Run it by itself, not in one command with `checkKotlinAbi`.

Two kinds of API need an opt-in:

- `@CallingProviderApi` marks what only a provider module uses: the provider contract and its types. It is left out of the API files and can change in any release. [`docs/adding-a-provider.md`](docs/adding-a-provider.md) says how a provider uses it.
- `@ThrowsInvalidBackendData` marks `LokalCallingSdk.call`, which throws when the backend's call data can't be read. The opt-in makes the caller handle that. It is public API and stays in the files.

## Try a change in an app

The demo, [`kmp/compose-consumer/`](../compose-consumer/README.md), and the React Native test app take the SDK from Maven by version, not from these sources. Publish your build to Maven Local, where both look first for Lokal's groups:

```sh
./gradlew publishToMavenLocal
```

A copy in Maven Local wins over the same version in Lokal's Maven repository, so remove it (`~/.m2/repository/com/lokalapps/sdk/calling`) when you're done.
