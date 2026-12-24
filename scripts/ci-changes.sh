#!/usr/bin/env bash
# Says which of CI's checks a change needs, from the paths it changes, one to a line on stdin.
#
#   git diff --name-only <base> HEAD | scripts/ci-changes.sh
#
# Prints two lines for $GITHUB_OUTPUT: kmp=true|false (the SDK's tests and the Compose demo) and
# react-native=true|false (the package's tests and its Expo checks). .github/workflows/ci.yml runs it first, and skips
# what a change can't affect. When a path isn't one it knows, it says both: a check run for nothing costs minutes, one
# skipped for a change it should have seen lets that change through.
#
# - The SDK's guides (kmp/sdk/docs/): kmp only. A test holds their JSON examples to the fixture.
# - The backend JSON fixture (react-native/lokal-calling-expo-sdk/test-fixtures/): both. The SDK's tests and the
#   package's read it.
# - Other docs (any other .md, LICENSE): neither.
# - kmp/sdk/: both. The React Native package's Kotlin is built on the SDK, and its Expo checks build that.
# - Anywhere else under kmp/ (the demo): kmp only.
# - react-native/: react-native only.
# - The workflows, scripts/, and the files that hold a version or a dependency's (gradle.properties, package.json,
#   package-lock.json, libs.versions.toml, and the demo's settings.gradle.kts): both. Each side reads them: the
#   package's tests hold every pin of Core's version to the one Calling builds on, the demo's two included.
# - No paths at all: both, since that isn't a change this was written for.
set -euo pipefail

kmp=false
react_native=false
seen=false
both() { kmp=true; react_native=true; }

while IFS= read -r path; do
    [ -n "$path" ] || continue
    seen=true
    case "$path" in
        .github/*|scripts/*|*gradle.properties|*package.json|*package-lock.json|*libs.versions.toml) both ;;
        kmp/compose-consumer/settings.gradle.kts) both ;;
        kmp/sdk/docs/*) kmp=true ;;
        react-native/lokal-calling-expo-sdk/test-fixtures/*) both ;;
        *.md|LICENSE) ;;
        kmp/sdk/*) both ;;
        kmp/*) kmp=true ;;
        react-native/*) react_native=true ;;
        *) both ;;
    esac
done

[ "$seen" = true ] || both
echo "kmp=$kmp"
echo "react-native=$react_native"
