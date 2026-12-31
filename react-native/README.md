# Lokal Calling for React Native

- [`lokal-calling-expo-sdk/`](lokal-calling-expo-sdk/README.md): the Expo package, `@lokal-dev/react-native-calling`. Its README is the guide for an app: setup, the JS API, permissions and pushes.
- [`expo-consumer/`](expo-consumer/README.md): the test app. It uses the package the way an app does, and stands in for a backend with made-up users.

The package gives JS the Kotlin SDK's API and adds no behaviour of its own, so the SDK's guides in [`kmp/sdk/docs/`](../kmp/sdk/docs/integrating-the-sdk.md) have the details. It builds on [`@lokal-dev/react-native-core`](https://github.com/lokal-app/lokal-core-mobile/blob/main/react-native/lokal-core-expo-sdk/README.md), which holds the app's one Kotlin project.

## Checks

From this folder:

```sh
npm install
npm --workspace @lokal-dev/react-native-calling test
```

That builds the config plugin, checks the JS API file (`lokal-calling-expo-sdk/api/react-native-calling.api`, rewritten with `npm --workspace @lokal-dev/react-native-calling run api:update`) and runs the Node tests.

The test app takes the Kotlin SDK from Maven by version. To try a change to the SDK, publish it to Maven Local first: `./gradlew publishToMavenLocal` from `kmp/sdk/`.

## Overrides

`package.json` here pins two packages above what their users ask for, to close security alerts in tools this folder only uses to build and test. Neither reaches an app that installs the package. npm reads overrides from this file only, never from the package's or the test app's.

- `css-select` 7 under `react-native-svg`, which asks for 5. It brings the fixed `css-what` and `domutils`. Remove it once `react-native-svg` asks for `css-select` 7 or later.
- `minimatch` 11 under `@expo/fingerprint`, which asks for 10. Remove it once `@expo/fingerprint` asks for `minimatch` 11 or later.

After a change to either, run `npm audit`, the checks above, and a call in the test app: its icons and graphs draw with `react-native-svg`.
