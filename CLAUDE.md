# Lokal Calling mobile

Voice calls for Lokal's apps (Kotlin Multiplatform, Android and iOS), on Agora RTC 4.6.4 (voice-only build) and Agora Signaling (RTM) 2.3.0, or on Stream Video, and Calling's React Native package. Built on Lokal Core.

- `kmp/sdk/`: the SDK, its own Gradle build. `core/` (the API apps use, the runtime and the provider contract), `providers/agora/` (the Agora provider, with a `host-contributor`), `providers/stream/` (the Stream provider, with a `host-contributor` and, for iOS, a Swift file the app's build compiles), `test-kit/` (a fake provider and the contract tests), `gradle-plugins/` (the settings plugin), `docs/` (the guides).
- `kmp/compose-consumer/`: the Compose Multiplatform demo, a separate Gradle build beside the SDK's, never a module of it. It takes the SDK from Maven by version. `tools/simulate_push.py` is its push relay: the demo has no backend.
- `react-native/`: the React Native (Expo) package, `@lokal-dev/react-native-calling` (`lokal-calling-expo-sdk/`), and its test app (`expo-consumer/`). They take the SDK from Maven by version too.

## Checks

From `kmp/sdk/`:

```bash
./gradlew :core:testAndroidHostTest :test-kit:testAndroidHostTest :providers:agora:testAndroidHostTest :providers:stream:testAndroidHostTest :core:iosSimulatorArm64Test :test-kit:iosSimulatorArm64Test :providers:agora:iosSimulatorArm64Test :providers:stream:iosSimulatorArm64Test :core:checkKotlinAbi :providers:agora:checkKotlinAbi :providers:stream:checkKotlinAbi validateLokalProducer publishToMavenLocal --continue
```

That also publishes to Maven Local, which the demo and the test app need. The iOS simulator tests need Xcode. `updateKotlinAbi` rewrites the `api/` files after a deliberate API change, and can't share a Gradle command with `checkKotlinAbi`.

The Stream tests use a fake transport on both platforms, so Stream's SDKs aren't needed. The Agora tests run on iOS with Agora weakly linked: they use fake transports, so Agora's frameworks aren't needed. One test, which drives the public SDK object, ends early on iOS: Agora creates that object at startup on the real main queue, which a test can't run.

From `react-native/`:

```bash
npm --workspace @lokal-dev/react-native-calling test
```

That builds the config plugin, checks the JS API file (`lokal-calling-expo-sdk/api/react-native-calling.api`, rewritten with `npm --workspace @lokal-dev/react-native-calling run api:update`) and runs the Node tests.

Demo: `./gradlew :androidApp:assembleDebug :shared:testDebugUnitTest` in `kmp/compose-consumer/`. Add `-Pminify` to check R8. The demo and the test app make real calls, so they read an Agora App ID and App Certificate, and a Stream API key and secret, from the ignored `local.properties` at the repository root. Never ask for that certificate or that secret, or read them.

## Rules

- Write brief, simple, descriptive sentences, in code comments and docs alike.
- No Compose in any module under `kmp/sdk/`. Any UI the SDK shows is native: Android notifications and plain activities.
- No Gradle property or flag an app must set, except a value only the app knows.
- No `!!` in Kotlin, including tests. Use a checked local, `?:`, `assertNotNull` or `getValue`.
- Don't check a vendor's rules in the SDK, such as Agora's limits on IDs or channel names. The backend and the vendor own those.
- The public API only grows within a major version. What `@CallingProviderApi` marks is the provider contract and may change in any release.
- The backend's JSON is a contract too: `react-native/lokal-calling-expo-sdk/test-fixtures/backend-json.json` holds it, the Kotlin and Node tests read it, and the guides' examples are checked against it. Change the three together.
- Test fixtures and sample data hold made-up values only.
- Keep `registerUnavailable`, provider `readiness`, and iOS `topViewController()`.

## Release

Calling and its React Native package share one version, and are released together, by one command from the repository root, on `main` with a clean git tree:

```bash
scripts/release-calling.sh <version>
```

It checks that the Core version Calling builds on (`lokal-core-sdk` in `kmp/sdk/gradle/libs.versions.toml`) is in Lokal's Maven repository, and final when `<version>` is. It checks Calling's public API against the last final release (`scripts/check-api-since-release.sh`): a removed or changed line in the `api/` files needs a version of the next major, and an added line needs at least the next minor. A data class's constructor and `copy` lines are the exception: they may change for a new last field with a default. A pre-release such as `1.0.0-rc.1` isn't compared with, so the API may change until `1.0.0`. A `-dev` version can't be released: `X.0.0-dev` is the placeholder a pull request that means to break the API sets, which is the only way the version changes outside a release (`scripts/check-version-change.sh`). CI runs both checks on every merge.

It then sets the version (`scripts/set-version.sh`: the Gradle `sdkVersion`, the package's `version`, the test app's pin, the demo's two and four lines of the docs; a final version also gets its heading in `CHANGELOG.md`, below **Unreleased**), runs the checks above, and opens a pull request for the version (`release/calling-v<version>`) that it puts in `main`'s merge queue. The description ends with CodeRabbit's ignore line, so a release isn't reviewed. Once that merges, it tags the merged commit `calling-v<version>` and pushes the tag. The tag starts `.github/workflows/publish-calling.yml`, which builds the release as a Maven repository of that one version (`./gradlew releaseArchive`, from `kmp/sdk/`), signs it with the repository's secrets and attaches it to a release on GitHub. The script waits for that, then starts the "Add a release" workflow of Lokal's Maven repository ([lokal-app/maven](https://github.com/lokal-app/maven)), which checks every file's signature before publishing, and waits until Calling can be downloaded. The workflow's last job waits for the same thing and then publishes the package to npm, from GitHub and with no stored token.

`--dry-run` stops before anything is committed, tagged or pushed. `--npm-by-hand` is for the package's first version only, which npm can't take from the workflow: the script then ends by printing the two commands that publish the tarball the workflow packed. Never reuse a version.

## Decisions already made

Don't re-argue these in reviews.

- Calls reach a closed app through the backend's push: the app's own push service passes data to `LokalCallingSdk.handlePush`. The SDK has no Firebase or PushKit dependency. Push services belong to the app.
- No "available for calls" switch and no presence: the backend owns who can be called.
- END is still sent after `NO_ANSWER`, because a push may have woken the other phone.
- A dropped call waits for its connection to come back (the connect data's `settings.call_reconnect_timeout_millis`, default 30 s), showing `RECONNECTING`.
