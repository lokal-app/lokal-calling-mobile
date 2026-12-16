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
