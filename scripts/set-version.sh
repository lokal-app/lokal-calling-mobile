#!/usr/bin/env bash
# Sets Calling's version everywhere it's kept: the Gradle version, the React Native package's version, the
# test app's pin, the Compose demo's two pins, and the four lines of the docs that name it. Refreshes the lock file.
#
#   scripts/set-version.sh <version>
#
# The release script runs it. Calling and its React Native package share one version, and both consumers in this
# repo are kept on it.
set -euo pipefail

PACKAGE='@lokal-dev/react-native-calling'

repo_dir="$(cd "$(dirname "$0")/.." && pwd)"
rn_dir="$repo_dir/react-native"
demo_dir="$repo_dir/kmp/compose-consumer"

version=${1:-}
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?$ ]] || { echo "usage: scripts/set-version.sh <version>" >&2; exit 2; }

# set_line <file> <the line's start, as a sed pattern> <the line's end, as a sed pattern>: writes the version between
# the two, and fails if the file has no such line, so a line that changed shape isn't passed over in silence. The
# start and the end are kept as they are, so the end may be the rest of a sentence.
set_line() {
    local file=$1 start=$2 end=$3
    # The version there now: its own characters only, so the end can't be found further along the line.
    local old='[0-9A-Za-z.-]*'
    grep -q "^[[:space:]]*$start$old$end\$" "$file" || { echo "set-version: $file has no line for the version: ${start//\\/}<version>${end//\\/}" >&2; exit 1; }
    # -i with a suffix, and the copy removed: the one form that both BSD sed (macOS) and GNU sed take.
    sed -i.bak "s/^\([[:space:]]*$start\)$old\($end\)\$/\1$version\2/" "$file"
    rm -f "$file.bak"
}

set_line "$repo_dir/kmp/sdk/gradle.properties" 'sdkVersion=' ''
set_line "$demo_dir/settings.gradle.kts" 'id("com\.lokalapps\.sdk\.calling\.settings") version "' '"'
set_line "$demo_dir/gradle/libs.versions.toml" 'calling-sdk = "' '"'
node - "$rn_dir/lokal-calling-expo-sdk/package.json" "$rn_dir/expo-consumer/package.json" "$version" "$PACKAGE" <<'NODE'
const fs = require('fs');
const [packageFile, appFile, version, name] = process.argv.slice(2);
const edit = (file, change) => {
  const json = JSON.parse(fs.readFileSync(file, 'utf8'));
  change(json);
  fs.writeFileSync(file, JSON.stringify(json, null, 2) + '\n');
};
edit(packageFile, (pkg) => { pkg.version = version; });
edit(appFile, (app) => { app.dependencies[name] = version; });
NODE

# The docs that tell a reader which version to ask for.
set_line "$repo_dir/kmp/sdk/README.md" 'The Kotlin Multiplatform SDK, for Android and iOS, version `' '`\. .*'
set_line "$repo_dir/kmp/sdk/docs/integrating-the-sdk.md" 'id("com\.lokalapps\.sdk\.calling\.settings") version "' '"'
set_line "$demo_dir/README.md" 'The demo selects SDK\/plugin `' '`\.'
set_line "$rn_dir/lokal-calling-expo-sdk/README.md" 'npm install @lokal-dev\/react-native-core@[^ ]* @lokal-dev\/react-native-calling@' ''

(cd "$rn_dir" && npm install --no-audit --no-fund > /dev/null)
# npm can be set not to write the lock file, and then leaves it on the old version without a word.
node - "$rn_dir/package-lock.json" "$version" <<'NODE'
const [lockFile, version] = process.argv.slice(2);
const packages = require(lockFile).packages || {};
const kept = [
  (packages['lokal-calling-expo-sdk'] || {}).version,
  ((packages['expo-consumer'] || {}).dependencies || {})['@lokal-dev/react-native-calling'],
];
if (!kept.every((value) => value === version)) {
  console.error(`set-version: npm install left react-native/package-lock.json without ${version}. Is npm set not to write the lock file (package-lock=false)?`);
  process.exit(1);
}
NODE
