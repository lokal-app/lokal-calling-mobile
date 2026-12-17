# Contributing

Calling runs real calls in the apps that use it, so a change here is checked carefully before it merges. Bug reports and fixes are welcome. For a new provider, a new feature or a change to the public API, please open an issue first, so we can agree on the shape before you write it.

## Build and test

You need JDK 17 or newer, Android SDK 36, Xcode and Node. The [README](README.md#build-locally) has the commands. In short, each block from the repository root, as are the later ones here:

```sh
cd kmp/sdk
./gradlew :core:testAndroidHostTest :test-kit:testAndroidHostTest :providers:agora:testAndroidHostTest :core:iosSimulatorArm64Test :test-kit:iosSimulatorArm64Test :providers:agora:iosSimulatorArm64Test :core:checkKotlinAbi :providers:agora:checkKotlinAbi
```

```sh
cd react-native
npm install
npm --workspace @lokal-dev/react-native-calling test
```

Without a Mac, the iOS simulator tests and the iOS half of the API check can't run; CI runs all of it when a pull request is merged.

CI also builds the Compose demo, to show that an app can build on what the change publishes. To do the same, publish to Maven Local and build the demo as its [README](kmp/compose-consumer/README.md) says. The demo and the test app make real calls, so they need an Agora project of your own.

## The public API

Calling's public API is written to the `api/` folders, and the checks fail when the code and those files disagree. Apps are built on one release and move to a later one, so within a major version the API only grows: a line may be added, never removed or changed. An app then moves with little or no change to its code. The two cases that can ask for a change are below: a list that gained an entry, and a data class that gained a field, which is also the one exception to "only grows".

After a deliberate change to the API, update the files and commit them with the change:

```sh
cd kmp/sdk && ./gradlew updateKotlinAbi
```

```sh
cd react-native && npm --workspace @lokal-dev/react-native-calling run api:update
```

Run `updateKotlinAbi` by itself, not in one command with `checkKotlinAbi`.

Read the diff. An added line is fine. A removed or changed line can only go into the next major version.

The React Native package's file writes out what each type holds, since an app reads those fields when it runs: a `field` line for each field of an object, and a `variant` line for each alternative of a union. So a renamed field is a removed line. One thing the lines can't say is which way a type goes: a new required field on a type the app fills in, such as the config plugin's options, is an added line that breaks that app. Make such a field optional.

CI holds a change to that (`scripts/check-api-since-release.sh`). It compares the files with those of the last final release, and stops a change that removed or changed a line, with what to do about it. Until 1.0.0 is released there's no final release to compare with, and the API may still change: a release candidate is there to show what's wrong.

### The provider contract

What a provider module needs from `core` has to be public for that. It carries a marker, `@CallingProviderApi`, and isn't part of the public API: it can change in any release, and an app that uses it gets a compile error. That covers `CallingProviderHandler`, `ProviderCall`, `ProviderCallState`, `ProviderCallContext`, `ProviderReadiness`, `CredentialSource`, `RejectReason`, and `LokalCallingSdk.register` and `registerUnavailable`. Marked types are left out of the `api/` files. It's safe because Calling's modules are always used together at one version.

Mark something only when no app needs it. Marking what a release already had in its `api/` files removes those lines, which is a break like any other.

### Data classes may gain a field

A new field changes a data class's constructor, `copy` and `componentN`, so the `api/` file shows it as a changed line. Calling allows it all the same, in a minor version, under three rules: the field goes at the end, it has a default value, and the changelog names it.

The reason: no other compiled library builds on these types, so an app that moves to the new version is compiled again and, as a rule, sees no difference. The exceptions are rare: code that takes a reference to the constructor or to `copy`, or that names every field by position. `CallingSettings`, `CallingOptions` and `CallState` are expected to gain fields from time to time.

Removing a field, renaming one, changing its type or moving it is a break.

The API check knows this rule. Where a data class gained a constructor or `copy` line, it doesn't count the old one as removed, and it prints the class's name so that the three rules are checked by a person. A field that was removed, renamed or retyped still loses its own line, and fails.

### Some lists grow

Within a major version Calling only adds API, and that includes new entries in its closed lists: a new `CallingProvider`, `CallingErrorCode`, `CallEndReason`, `CallType` or `AudioRoute`, a new kind of `CallingEvent`. An app built on an older release then meets a value it has never heard of. So an app's `when` over one of them needs an `else` branch that does something safe, and the guides say so. In Kotlin, a `when` with no `else` stops compiling when the app moves to the version that added the entry: that is the one way a release that only adds can make an app change its code. In the React Native package the same holds for the unions. There the new value just arrives when the app runs, and TypeScript stops only an app that checks a union down to `never`.

Adding an entry is a minor release. Removing or renaming one is a break.

### The backend's JSON

What a backend sends the SDK and receives from it is a contract too, with another team on the other side. [The backend contract](kmp/sdk/docs/backend-contract.md) has it, and `react-native/lokal-calling-expo-sdk/test-fixtures/backend-json.json` holds one example of each message. Kotlin tests check that the SDK produces and reads exactly those, a Node test checks the test app's token server against them, and another test holds the guides' examples to the file. Change the code, the fixture and the guides together.

Within a major version:

- A key is never removed or renamed, and its type never changes.
- A key may be added in a minor version. A backend ignores keys it doesn't know, and so does the SDK.
- `reason_code` is for matching. `reason_message` is text for people and may change.
- New provider codes and new `scope` values may appear.

The fixture holds made-up values only.

### Names in build files

An app's build files name parts of Calling as text, and nothing checks those names against an `api/` file. They are part of what apps depend on, and renaming one is a break:

- The settings plugin's id, `com.lokalapps.sdk.calling.settings`, the `calling { }` block and its `providers` list, and the `LokalCallingProvider` names.
- The React Native config plugin's options (`providers`, `callUrl`, `notification`), and the Gradle property it writes, `lokalCallingProviders`.
- The Android manifest names an app may set: the meta-data `com.lokalapps.sdk.calling.CALL_URL` and `com.lokalapps.sdk.calling.SHOW_OVER_LOCK_SCREEN`.

### Replacing something

Keep the old thing working, marked as deprecated, and add the new one beside it: `@Deprecated` in Kotlin, a `/** @deprecated */` comment in the React Native package's types. Nothing was removed, so the change goes into the next minor version.

### Breaking the API on purpose

Before the first final release, 1.0.0, there's nothing to do: the API may change, and CI refuses a placeholder, which would only get in the way of releasing 1.0.0.

After it, that's a maintainer's decision. The change says so by setting Calling's version to the next major's placeholder, in the same pull request. With `main` at any 1.x version, that's:

```sh
scripts/set-version.sh 2.0.0-dev
```

Once 2.0.0 is out it's `3.0.0-dev`, and so on: CI's message has the one that applies. Between a placeholder and that major's final release (at `2.0.0-rc.1`, say) it's as before 1.0.0: the API may change, and CI refuses a placeholder. A `-dev` version only means "the next release is a major one, and the API may break". It's never released: the release sets a real version of that major over it.

### What Calling runs on

What an app has to have to use Calling is part of what it depends on, like the API.

- **Expo.** The React Native package supports Expo SDK 54 and later, for the whole of a major version. The number is the `expo` range in the package's `peerDependencies`. Raising it would stop an app on the earlier Expo from installing the package, so it can only go into the next major version, set with the placeholder like any break. The same check that holds the API holds this. Lowering it breaks nobody. `lokal-calling-expo-sdk/scripts/check-expo-sdks.sh` installs and prebuilds the package in a new app on the lowest and the newest Expo SDK, and CI runs it.
- **iOS.** Calling runs on what Core runs on, iOS 15.1 and later. The package's pod reads the number from Core's package, and no provider may need more.
- **Android.** `minSdk` is 24 (`android-minSdk` in `kmp/sdk/gradle/libs.versions.toml`). No check holds it, so hold it by hand: raising it is a break too.
- **Lokal Core.** Calling is built on one version of Core (`lokal-core-sdk` in the same file), and an app pairs it with that Core or a newer one of the same major version. The two version numbers are otherwise independent. Core's plugin stops an app's build when Calling was built on a newer Core than the app's, or on another major version of it, so the release that moves Calling to Core's next major version is a major release of Calling.

### The version

The version is `sdkVersion` in `kmp/sdk/gradle.properties`, and the React Native package, the test app, the demo and four lines of the docs carry the same number. `scripts/set-version.sh` writes them all.

Outside a release, the placeholder is the only way the version changes (`scripts/check-version-change.sh`). A release sets the version, in a pull request that changes nothing else, which `scripts/release-calling.sh` opens. It's always later than the one `main` has. What it may be follows from what merged since the last final release:

| Since the last final release | The next release is | After 1.0.0 |
|---|---|---|
| The API is as it was | a patch | 1.0.1 |
| The API gained something | a minor | 1.1.0 |
| The API lost or changed something | a major | 2.0.0 |

## Rules for the SDK's modules

- **No Compose.** No module under `kmp/sdk/` depends on Jetpack Compose or Compose Multiplatform, directly or through another library. An app with any UI can then use Calling. What the SDK shows itself is native: Android's notifications and plain activities, iOS's CallKit. The demo is a separate build so that it can use Compose freely.
- **Nothing for the app to switch on.** The SDK works out what it needs at build time from the providers the app lists. Don't add a Gradle property or flag an app must set for Calling to build right, unless only the app can know the value.
- **Depend on a vendor's SDK, never copy it.** A provider names its vendor's SDK as a dependency at one version. No vendor code, binary or asset is committed here.
- **Don't check a vendor's rules.** The SDK doesn't check Agora's limits on IDs or channel names. The backend and the vendor own those.
- **No push service.** The SDK depends on neither Firebase nor PushKit. The app's own push service receives a push and hands its data to `LokalCallingSdk.handlePush`.
- **No real data.** Test fixtures and sample data use made-up values: no real token, App ID, certificate, phone number or name.
- **A call always ends.** Whatever a provider's SDK does, each call the app started or received ends exactly once, as ended or failed.
- **No `!!` in Kotlin,** tests included.

## Adding a provider

[`kmp/sdk/docs/adding-a-provider.md`](kmp/sdk/docs/adding-a-provider.md) is the guide: the contract a provider implements, the contract tests every provider runs against itself, and the code's layout.

## Pull requests

- Branch from `main`, and keep a pull request to one change.
- Add or update tests for what you change.
- CI must pass: the Kotlin and React Native checks run when a maintainer sends the pull request to the merge queue, on `main` with the change applied. It's merged only if they pass, so run the checks above yourself first. CI runs only the checks a change can affect, by the paths it touches: a change to the root docs runs none of the long ones, and one to the React Native package doesn't run the SDK's tests. [`scripts/ci-changes.sh`](scripts/ci-changes.sh) has the rules, and runs everything for a path it doesn't know.
- Add a line to [CHANGELOG.md](CHANGELOG.md) under **Unreleased** when the change is one a user of Calling would notice. A final release puts its heading below **Unreleased**, so those lines become its own.

## Licence

Calling is under the [Apache License 2.0](LICENSE). By contributing, you agree your contribution is under the same licence.
