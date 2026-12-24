#!/usr/bin/env bash
# Checks the package on each Expo SDK it supports: packs it as npm would publish it, installs that with Core's
# package in a new app made from Expo's template for the SDK, and runs `expo prebuild` for Android and iOS. That
# shows the package installs beside that Expo (peerDependencies), that the two config plugins run on that Expo's
# templates, and that they leave Calling in the app's build. On iOS, prebuild also builds the app's Kotlin framework,
# Calling included, which reads the template's Xcode project; that needs a Mac. It doesn't build the app.
#
#   scripts/check-expo-sdks.sh             every SDK from the lowest supported to the test app's
#   scripts/check-expo-sdks.sh --lowest    the lowest only
#   scripts/check-expo-sdks.sh --newest    the newest only
#   scripts/check-expo-sdks.sh 54 55       these SDKs
#   scripts/check-expo-sdks.sh --from-maven-local ...    the same, and fails unless Maven Local has the SDK
#
# The lowest is the `expo` range in package.json. The test app (../expo-consumer) is on the newest. CI checks those
# two when a change merges, each in a job of its own: the lowest is where using something new breaks, and the newest
# is where Expo's template changed last.
#
# The framework is built from Calling's Kotlin libraries at the package's version: from Maven Local when this
# computer has them there (./gradlew publishToMavenLocal, from kmp/sdk), else from Lokal's Maven repository. A
# version that is in neither place, and a Linux machine, which can't build for iOS, leave iOS out, with a line that
# says so.
#
# --from-maven-local fails in both of those cases, and when the version is only in Lokal's Maven repository. CI
# publishes the SDK to Maven Local first and gives it, so it checks the change and never the last release.
#
# Adapted from Lokal Core's script of the same name. The app names both providers, and has no keys of theirs: none
# is needed to build.
set -euo pipefail

package="$(cd "$(dirname "$0")/.." && pwd)"
consumer="$package/../expo-consumer"
catalog="$package/../../kmp/sdk/gradle/libs.versions.toml"
MAVEN_REPOSITORY='https://maven.getlokalapp.com'
PROVIDERS='["agora","stream"]'

# The file's path goes to Node as an argument: in the script's text, a quote in a folder's name would end the string.
major() { node -p "(/\\d+/.exec(require(process.argv[1]).$2) || [])[0] || ''" "$1"; }

usage() { echo "usage: scripts/check-expo-sdks.sh [--from-maven-local] [--lowest | --newest | <sdk>...]" >&2; exit 2; }

# --from-maven-local may stand anywhere. It's taken out here, and the rest is read as before.
from_maven_local=false
rest=()
for arg in "$@"; do
  if [ "$arg" = --from-maven-local ]; then from_maven_local=true; else rest+=("$arg"); fi
done
# ${rest[@]+...}: bash before 4.4 takes an empty array for an unset variable.
set -- ${rest[@]+"${rest[@]}"}

if [ "$#" -gt 0 ] && [[ $1 != --* ]]; then
  sdks=("$@")
  for sdk in "${sdks[@]}"; do [[ $sdk =~ ^[0-9]+$ ]] || usage; done
else
  [ "$#" -le 1 ] || usage
  lowest="$(major "$package/package.json" peerDependencies.expo)"
  newest="$(major "$consumer/package.json" dependencies.expo)"
  if [ -z "$lowest" ] || [ -z "$newest" ] || [ "$lowest" -gt "$newest" ]; then
    echo "Can't tell which Expo SDKs to check: the package's lowest is '$lowest', and the test app is on '$newest'." >&2
    exit 1
  fi
  sdks=()
  case "${1:-}" in
    '') for ((sdk = lowest; sdk <= newest; sdk++)); do sdks+=("$sdk"); done ;;
    --lowest) sdks=("$lowest") ;;
    --newest) sdks=("$newest") ;;
    *) usage ;;
  esac
fi

calling="$(node -p "require(process.argv[1]).version" "$package/package.json")"
# The Core that Calling is built on: its package is installed beside Calling's, at that version.
core="$(sed -n 's/^lokal-core-sdk = "\(.*\)"$/\1/p' "$catalog")"
[ -n "$core" ] || { echo "$catalog doesn't name the Core version Calling builds on (lokal-core-sdk)." >&2; exit 1; }

platform=all
maven_local=false
if [ "$(uname)" != Darwin ]; then
  if $from_maven_local; then
    echo "--from-maven-local checks iOS, which needs a Mac." >&2
    exit 1
  fi
  platform=android
  echo "Not a Mac: checking Android only."
elif [ -e "$HOME/.m2/repository/com/lokalapps/sdk/calling/core/$calling/core-$calling.pom" ]; then
  maven_local=true
  echo "Calling $calling is in Maven Local: the iOS framework is built from there."
elif $from_maven_local; then
  echo "Calling $calling isn't in Maven Local. Publish it first: ./gradlew publishToMavenLocal, from kmp/sdk." >&2
  exit 1
else
  # 404 is a version that isn't published. Anything else but 200 is the network, which mustn't pass for that.
  pom="$MAVEN_REPOSITORY/com/lokalapps/sdk/calling/core/$calling/core-$calling.pom"
  status="$(curl --silent --max-time 30 --head --location --output /dev/null --write-out '%{http_code}' "$pom" || true)"
  case "$status" in
    200) ;;
    404)
      platform=android
      echo "Calling $calling isn't in Lokal's Maven repository, as before its release, or in Maven Local: checking Android only."
      ;;
    *)
      echo "Couldn't ask Lokal's Maven repository for Calling $calling (HTTP $status). Run this again." >&2
      exit 1
      ;;
  esac
fi

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

echo "Packing the package"
(cd "$package" && npm pack --silent --pack-destination "$work" > /dev/null)
tarball="$(ls "$work"/*.tgz)"

# The apps first, one at a time: npx puts create-expo-app in a folder they'd all write to at once.
for sdk in "${sdks[@]}"; do
  app="$work/app$sdk"
  (cd "$work" && npx --yes create-expo-app@latest "app$sdk" --template "blank-typescript@sdk-$sdk" --no-install --yes > /dev/null)

  # Both plugins, Core's first, and the two names prebuild would otherwise ask for.
  node -e '
    const fs = require("fs");
    const [app, providers, mavenLocal] = process.argv.slice(1);
    const file = app + "/app.json";
    const config = JSON.parse(fs.readFileSync(file, "utf8"));
    config.expo.ios = { ...config.expo.ios, bundleIdentifier: "com.example.expocheck" };
    config.expo.android = { ...config.expo.android, package: "com.example.expocheck" };
    config.expo.plugins = [
      ...(config.expo.plugins || []),
      mavenLocal === "true" ? ["@lokal-dev/react-native-core", { useMavenLocal: true }] : "@lokal-dev/react-native-core",
      ["@lokal-dev/react-native-calling", { providers: JSON.parse(providers) }],
    ];
    fs.writeFileSync(file, JSON.stringify(config, null, 2));
  ' "$app" "$PROVIDERS" "$maven_local"
done

# Then every app's packages at the same time, which is most of the wait. With the app's own dependencies: npm fails
# here if the package's peerDependencies refuse this Expo.
echo "Installing in a new app on Expo SDK ${sdks[*]}"
installs=()
for sdk in "${sdks[@]}"; do
  (cd "$work/app$sdk" && npm install --no-audit --no-fund --silent "@lokal-dev/react-native-core@$core" "$tarball" > "$work/install$sdk.log" 2>&1) &
  installs+=("$!")
done
failed=false
for i in "${!sdks[@]}"; do
  if ! wait "${installs[$i]}"; then
    echo "Expo SDK ${sdks[$i]}: npm couldn't install the packages:" >&2
    cat "$work/install${sdks[$i]}.log" >&2
    failed=true
  fi
done
! $failed || exit 1

for sdk in "${sdks[@]}"; do
  echo
  echo "Expo SDK $sdk"
  app="$work/app$sdk"
  installed="$(major "$app/node_modules/expo/package.json" version)"
  if [ "$installed" != "$sdk" ]; then
    echo "Expo's template for SDK $sdk installed Expo $installed." >&2
    exit 1
  fi

  (cd "$app" && CI=1 npx expo prebuild --clean --no-install --platform "$platform")

  # Core's host project, and Calling in it: the providers where each platform's half writes the app's settings, and
  # Calling's settings plugin named in the Android build.
  made=(.lokal-kmp/host/build.gradle.kts android/gradle.properties)
  [ "$platform" = android ] || made+=(.lokal-kmp/gradle.properties)
  for file in "${made[@]}"; do
    if [ ! -e "$app/$file" ]; then
      echo "Expo SDK $sdk: prebuild left no $file in the app." >&2
      exit 1
    fi
    case "$file" in *gradle.properties)
      if ! grep -q '^lokalCallingProviders=agora,stream$' "$app/$file"; then
        echo "Expo SDK $sdk: $file doesn't list the app's providers." >&2
        exit 1
      fi
    esac
  done
  if ! grep -q 'com\.lokalapps\.sdk\.calling\.settings' "$app/android/settings.gradle"; then
    echo "Expo SDK $sdk: android/settings.gradle doesn't name Calling's settings plugin." >&2
    exit 1
  fi
  if [ "$platform" != android ] && ! grep -q 'LokalReactNativeCalling' "$app/ios/Podfile.lock" 2> /dev/null; then
    # prebuild is run with --no-install, so there is a lock file only where the template ships one.
    [ ! -e "$app/ios/Podfile.lock" ] || { echo "Expo SDK $sdk: the pod LokalReactNativeCalling isn't in ios/Podfile.lock." >&2; exit 1; }
  fi
  echo "Expo SDK $sdk: installed and prebuilt ($platform)"
done
