#!/usr/bin/env bash
# Checks how a change to main changes Calling's version, if it does.
#
#   scripts/check-version-change.sh <base> [--each-commit]
#
# The version main has is the last one released, and it changes in two ways only:
#
# - A release sets the next version, in a pull request that changes nothing but the version: that's what
#   scripts/release-calling.sh opens. So every version is one commit, and nothing else rides in with it. A final
#   release's also has the version's heading in CHANGELOG.md, below "Unreleased".
# - A change that means to break the API sets the next line's placeholder, 2.0.0-dev after any 1.x, in the same pull
#   request. It says the next release is a major one, which is what lets the change past the API check
#   (scripts/check-api-since-release.sh). A placeholder is never released: the release sets a real 2.x over it.
#   Until the line main is on has a final release (before 1.0.0, and again before 2.0.0) there's no API to break
#   yet, and no placeholder.
#
# Anything else fails here, with what to do about it. <base> is the commit main was at: the change is <base>..HEAD,
# taken as one. With --each-commit every commit since <base> is taken by itself, for a push that brought several
# pull requests.
#
# CI runs it on every change to main (.github/workflows/ci.yml).
set -euo pipefail

repo_dir="$(cd "$(dirname "$0")/.." && pwd)"
cd "$repo_dir"

# Where the version is kept: what scripts/set-version.sh writes, and the changelog, where scripts/release-calling.sh
# writes a final release's heading.
CHANGELOG=CHANGELOG.md
# The docs that tell a reader which version to ask for: one line each.
DOCS=(
    kmp/sdk/README.md
    kmp/sdk/docs/integrating-the-sdk.md
    kmp/compose-consumer/README.md
    react-native/lokal-calling-expo-sdk/README.md
)
VERSION_FILES=(
    kmp/sdk/gradle.properties
    react-native/lokal-calling-expo-sdk/package.json
    react-native/expo-consumer/package.json
    react-native/package-lock.json
    kmp/compose-consumer/settings.gradle.kts
    kmp/compose-consumer/gradle/libs.versions.toml
    "${DOCS[@]}"
    "$CHANGELOG"
)

base=${1:-}
each=false
[ "${2:-}" != --each-commit ] || each=true
[ -n "$base" ] && { [ $# -eq 1 ] || { $each && [ $# -eq 2 ]; }; } \
    || { echo "usage: scripts/check-version-change.sh <base> [--each-commit]" >&2; exit 2; }
git rev-parse -q --verify "$base^{commit}" > /dev/null || { echo "check-version-change: $base isn't a commit here" >&2; exit 2; }

# Nothing, for a commit that doesn't have the file: one from before the version was kept there.
version_at() {
    { git show "$1:kmp/sdk/gradle.properties" 2> /dev/null || true; } | sed -n 's/^sdkVersion=//p'
}
# The version lines a commit has, as they are, in every form a properties file takes a key in: "sdkVersion=", and
# also "sdkVersion = ", "sdkVersion:" and "sdkVersion " with a space. An empty one counts: it's the last that the build takes.
entries_at() {
    { git show "$1:kmp/sdk/gradle.properties" 2> /dev/null || true; } | grep -E '^[[:space:]]*sdkVersion([[:space:]=:]|$)' || true
}
# The other files that keep the version, with the line each has for it. A JSON file is read as JSON
# (json_has_version), and its line here is only what a message shows: the lock file is held by the package's own
# entry and by the test app's entry for it.
pins() {
    cat <<PINS
react-native/lokal-calling-expo-sdk/package.json|"version": "$1"
react-native/expo-consumer/package.json|"@lokal-dev/react-native-calling": "$1"
react-native/package-lock.json|"version": "$1" for lokal-calling-expo-sdk, or no "@lokal-dev/react-native-calling": "$1" for expo-consumer
kmp/compose-consumer/settings.gradle.kts|id("com.lokalapps.sdk.calling.settings") version "$1"
kmp/compose-consumer/gradle/libs.versions.toml|calling-sdk = "$1"
kmp/sdk/README.md|version \`$1\`.
kmp/sdk/docs/integrating-the-sdk.md|id("com.lokalapps.sdk.calling.settings") version "$1"
kmp/compose-consumer/README.md|SDK/plugin \`$1\`.
react-native/lokal-calling-expo-sdk/README.md|@lokal-dev/react-native-calling@$1
PINS
}
# pin_in <file> <version>: the line one of them has for the version.
pin_in() {
    local file line
    while IFS='|' read -r file line; do
        [ "$file" != "$1" ] || echo "$line"
    done < <(pins "$2")
}
# json_without_version <commit> <file>: a JSON file as that commit has it, without the fields the version is kept in
# there, each by its place in the file: a field of the same name anywhere else stays. Nothing, for a file the commit
# doesn't have or that isn't JSON.
json_without_version() {
    { git show "$1:$2" 2> /dev/null || true; } | node -e '
        const file = process.argv[1];
        const name = "@lokal-dev/react-native-calling";
        let text = "";
        process.stdin.on("data", (chunk) => (text += chunk)).on("end", () => {
            let json;
            try { json = JSON.parse(text); } catch (error) { return; }
            const drop = (object, key) => { if (object && typeof object === "object") delete object[key]; };
            if (file.endsWith("lokal-calling-expo-sdk/package.json")) {
                drop(json, "version");
            } else if (file.endsWith("expo-consumer/package.json")) {
                drop(json.dependencies, name);
            } else if (file.endsWith("package-lock.json")) {
                const packages = json.packages || {};
                drop(packages["lokal-calling-expo-sdk"], "version");
                drop((packages["expo-consumer"] || {}).dependencies, name);
            }
            console.log(JSON.stringify(json, null, 2));
        });' "$2" 2> /dev/null || true
}
# json_has_version <commit> <file> <version>: whether a JSON file, as that commit has it, holds the version in each
# field it's kept in there, by the field's place in the file: the same text in another field doesn't count. These are
# the fields json_without_version leaves out.
json_has_version() {
    { git show "$1:$2" 2> /dev/null || true; } | node -e '
        const [file, version] = process.argv.slice(1);
        const name = "@lokal-dev/react-native-calling";
        let text = "";
        process.stdin.on("data", (chunk) => (text += chunk)).on("end", () => {
            let json;
            try { json = JSON.parse(text); } catch (error) { process.exit(1); }
            let kept = [];
            if (file.endsWith("lokal-calling-expo-sdk/package.json")) {
                kept = [json.version];
            } else if (file.endsWith("expo-consumer/package.json")) {
                kept = [(json.dependencies || {})[name]];
            } else if (file.endsWith("package-lock.json")) {
                const packages = json.packages || {};
                kept = [
                    (packages["lokal-calling-expo-sdk"] || {}).version,
                    ((packages["expo-consumer"] || {}).dependencies || {})[name],
                ];
            }
            process.exit(kept.length > 0 && kept.every((value) => value === version) ? 0 : 1);
        });' "$2" "$3" 2> /dev/null
}
# pins_missing <commit> <version>: the files that commit has without their line for <version>, one a line.
pins_missing() {
    local file line
    while IFS='|' read -r file line; do
        case "$file" in
            *.json) json_has_version "$1" "$file" "$2" || echo "$file, which has no $line" ;;
            # A build file's line starts with it: the same text in a comment doesn't set anything.
            *.kts | *.toml)
                { git show "$1:$file" 2> /dev/null || true; } \
                    | awk -v want="$line" '{ sub(/^[[:space:]]+/, "") } index($0, want) == 1 { found = 1 } END { exit !found }' \
                    || echo "$file, which has no $line" ;;
            # A doc's can be anywhere on its line. One that goes on is another version: 1.0.0 isn't in 1.0.0-rc.1.
            *)
                { git show "$1:$file" 2> /dev/null || true; } \
                    | WANT="$line" awk '{ while ((i = index($0, ENVIRON["WANT"])) > 0) { $0 = substr($0, i + length(ENVIRON["WANT"])); if (ENVIRON["WANT"] !~ /[0-9A-Za-z]$/ || $0 !~ /^(-|[.]?[0-9A-Za-z])/) found = 1 } } END { exit !found }' \
                    || echo "$file, which has no $line" ;;
        esac
    done < <(pins "$2")
}
# check_pins <commit> <old> <new>: says which of them the commit leaves without <new> and returns 1, or returns 0.
check_pins() {
    local to=$1 old=$2 new=$3 missing
    missing="$(pins_missing "$to" "$new")"
    [ -n "$missing" ] || return 0
    if [ "$old" = "$new" ]; then
        cat <<MESSAGE
This change leaves Calling's version at $new in kmp/sdk/gradle.properties, and changes it somewhere else it's kept:

$(sed 's/^/  /' <<< "$missing")

Why this fails
  The version is kept in several files, and they agree: the React Native package, the test app and the demo are
  all on the version main is at.

How to pass
  Put them back with the script, which writes them all:
      scripts/set-version.sh $new
MESSAGE
        return 1
    fi
    cat <<MESSAGE
This change sets Calling's version from $old to $new in kmp/sdk/gradle.properties, and not everywhere it's kept:

$(sed 's/^/  /' <<< "$missing")

Why this fails
  The version is kept in several files, and a release needs them to agree: the React Native package would be
  published as one version and take the Kotlin SDK at another.

How to pass
  Set it with the script, which writes them all:
      scripts/set-version.sh $new
MESSAGE
    return 1
}
line_of() {
    [[ $1 =~ ^([0-9]+)\.([0-9]+)\. ]]
    if [ "${BASH_REMATCH[1]}" = 0 ]; then echo "0.${BASH_REMATCH[2]}"; else echo "${BASH_REMATCH[1]}"; fi
}
# One line holding one version.
is_version() {
    [ "$(grep -c . <<< "$1")" = 1 ] && [[ $1 =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?$ ]]
}
# later_version <old> <new>: whether <new> comes after <old>, as versions are ordered: 2.1.0 after 2.0.9, 2.2.0 after
# 2.2.0-rc.1, and rc.10 after rc.2.
later_version() {
    node -e '
        const parse = (version) => {
            const dash = version.indexOf("-");
            // As whole numbers of any length: a Number rounds one past 16 digits.
            const core = (dash < 0 ? version : version.slice(0, dash)).split(".").map(BigInt);
            return [core, dash < 0 ? null : version.slice(dash + 1).split(".")];
        };
        const compare = (a, b) => {
            const [coreA, preA] = parse(a);
            const [coreB, preB] = parse(b);
            for (let i = 0; i < 3; i++) if (coreA[i] !== coreB[i]) return coreA[i] < coreB[i] ? -1 : 1;
            if (!preA || !preB) return preA ? -1 : preB ? 1 : 0;
            for (let i = 0; i < Math.max(preA.length, preB.length); i++) {
                if (preA[i] === undefined) return -1;
                if (preB[i] === undefined) return 1;
                const numberA = /^[0-9]+$/.test(preA[i]);
                const numberB = /^[0-9]+$/.test(preB[i]);
                if (numberA && numberB) {
                    if (BigInt(preA[i]) !== BigInt(preB[i])) return BigInt(preA[i]) < BigInt(preB[i]) ? -1 : 1;
                } else if (numberA !== numberB) {
                    return numberA ? -1 : 1;
                } else if (preA[i] !== preB[i]) {
                    return preA[i] < preB[i] ? -1 : 1;
                }
            }
            return 0;
        };
        process.exit(compare(process.argv[1], process.argv[2]) < 0 ? 0 : 1);' "$1" "$2"
}
next_line_version() {
    [[ $1 =~ ^([0-9]+)\.([0-9]+)\. ]]
    if [ "${BASH_REMATCH[1]}" = 0 ]; then echo "0.$((BASH_REMATCH[2] + 1)).0"; else echo "$((BASH_REMATCH[1] + 1)).0.0"; fi
}

# Checks the change <from>..<to>. Says what's wrong and returns 1, or returns 0.
check() {
    local from=$1 to=$2 old new entries others placeholder released tag tagged file stray
    old="$(version_at "$from")"
    new="$(version_at "$to")"
    # A commit from before the version was kept here has none: nothing to compare.
    [ -n "$old" ] || return 0
    if [ -z "$new" ]; then
        cat <<MESSAGE
This change takes Calling's version, $old, out of kmp/sdk/gradle.properties.

Why this fails
  That file's sdkVersion= line is where the version is kept: the build, the release scripts and these checks
  read it there.

How to pass
  Put the line back as it was:
      sdkVersion=$old
MESSAGE
        return 1
    fi
    # A backslash writes a key another way ("sdkVersio\u006e") or joins a line to the one before it, and the build
    # would then read a version these checks don't see.
    # Not "grep -q", here or below: it stops reading at the first match, and git, cut off, would fail the pipeline.
    if git show "$to:kmp/sdk/gradle.properties" | grep -F '\' > /dev/null; then
        cat <<MESSAGE
This change leaves a backslash in kmp/sdk/gradle.properties:

$(git show "$to:kmp/sdk/gradle.properties" | grep -nF '\' | sed 's/^/  /')

Why this fails
  In a properties file a backslash can write a key in another form, or join a line to the one before it. The build
  could then take Calling's version from a line these checks don't read as the version's.

How to pass
  Write the line without a backslash.
MESSAGE
        return 1
    fi
    # Unchanged, with the lines it had: a second line, even an empty one after the first, is a change.
    entries="$(entries_at "$to" | grep -c '' || true)"
    if [ "$old" = "$new" ] && { [ "$entries" = 1 ] || [ "$(entries_at "$from")" = "$(entries_at "$to")" ]; }; then
        # The other files still have it too: a change that moved one of them alone would leave a pin on a version
        # main isn't at. One made before the pins were kept in step has nothing to hold.
        if is_version "$new" && [ -z "$(pins_missing "$from" "$old")" ]; then
            check_pins "$to" "$old" "$new"
            return
        fi
        return 0
    fi
    # One line, and a version: the checks below, and everything that reads the file, take it for one.
    if [ "$entries" != 1 ] || ! is_version "$new"; then
        cat <<MESSAGE
This change leaves kmp/sdk/gradle.properties with this for Calling's version:

$(entries_at "$to" | sed 's/^/  /')

Why this fails
  The version is one sdkVersion= line holding one version, such as 1.2.0 or 1.2.0-rc.1. With two lines, the
  build takes the last, and these checks can't tell which is meant.

How to pass
  Leave one line, with the version main has$(is_version "$old" && printf ':\n      sdkVersion=%s' "$old" || echo .)
MESSAGE
        return 1
    fi
    # What main had wasn't a version: only a push round these checks leaves that, and this change puts it right.
    is_version "$old" || return 0

    if [[ $new == *-dev ]]; then
        if [[ $old == *-dev ]]; then
            cat <<MESSAGE
This change sets Calling's version from $old to $new.

Why this fails
  main is at a placeholder already: $old says the next release is a major one, and that's all a placeholder
  says. There's nothing for another one to add.

How to pass
  Leave the version as it is:
      scripts/set-version.sh $old
  To release, run scripts/release-calling.sh with a real version of the $(line_of "$old").x line.
MESSAGE
            return 1
        fi
        placeholder="$(next_line_version "$old")-dev"
        # A placeholder lets a change break the API of a final release of the line main is on. Before that line has
        # one (at 1.0.0-rc.1, and again at 2.0.0-rc.1) its API may change as it is, and the next line's placeholder
        # would only keep that final release from being made: from a main at 2.0.0-dev, 1.0.0 can't be released.
        # A final version on main is a final release, or one being made: its tag comes after its commit merges.
        # Any final release of the line will do, not the nearest tag: that may be another line's, merged in.
        released=''
        if [[ $old != *-* ]]; then
            released=$old
        else
            while IFS= read -r tag; do
                tagged=${tag#calling-v}
                [[ $tagged =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || continue
                [ "$(line_of "$tagged")" != "$(line_of "$old")" ] || { released=$tagged; break; }
            done < <(git tag --merged "$to" --list 'calling-v*')
        fi
        if [ -z "$released" ]; then
            cat <<MESSAGE
This change sets Calling's version from $old to $new.

Why this fails
  A -dev version is the placeholder a change sets to break the API of a final release. main is at $old, and no
  final release of the $(line_of "$old").x line is tagged before this commit: until ${old%%-*} is out, that line's API may
  change without a placeholder, and the next line's would keep ${old%%-*} from being released.

How to pass
  Leave the version as it is:
      scripts/set-version.sh $old
  The change itself needs nothing more. If that line does have a final release and its tag is missing here,
  fetch the tags and run this again: git fetch --tags

More: "The public API" in CONTRIBUTING.md.
MESSAGE
            return 1
        fi
        if [ "$new" = "$placeholder" ]; then
            check_pins "$to" "$old" "$new"
            return
        fi
        cat <<MESSAGE
This change sets Calling's version from $old to $new.

Why this fails
  A -dev version is a placeholder with one meaning: the next release is a major one, and the API may break. It's
  never released. The version on main is $old, so the only placeholder there can be is $placeholder.

How to pass: choose one
  1. You mean to break the API:
         scripts/set-version.sh $placeholder
  2. You don't:
         scripts/set-version.sh $old
     A version that isn't a placeholder is set by releasing it: scripts/release-calling.sh <version>.
MESSAGE
        return 1
    fi

    # A real version. After a placeholder, it's one of the line the placeholder declared.
    if [[ $old == *-dev ]] && [ "$(line_of "$new")" != "$(line_of "$old")" ]; then
        cat <<MESSAGE
This change sets Calling's version from $old to $new.

Why this fails
  main is at $old: a change that broke the API said, with that placeholder, that the next release is a major
  one. $new isn't on the $(line_of "$old").x line, so an app would take it as an update within the line it's on, and break.

How to pass
  Release a version of the $(line_of "$old").x line, or a pre-release of one:
      scripts/release-calling.sh ${old%-dev}
MESSAGE
        return 1
    fi

    # A release goes forward. One that went back would put main's code out under an earlier version's name. A
    # placeholder isn't a release, and "dev" has no place in the order: 2.0.0-alpha.1 is the first release after
    # 2.0.0-dev, and the check above has held it to the placeholder's line.
    if [[ $old != *-dev ]] && ! later_version "$old" "$new"; then
        cat <<MESSAGE
This change sets Calling's version from $old to $new, which is earlier.

Why this fails
  A release is main as it is, and main already holds what $old has. Released as $new, an app that asked for a
  version before $old would get code from after it.

How to pass
  Release a version after $old: scripts/release-calling.sh <version>.
MESSAGE
        return 1
    fi

    # Only a release sets a real version, and a release changes nothing else: no other file, and in the files that
    # keep the version, no line but the ones scripts/set-version.sh writes. A line that went is one of those with
    # the old version, and a line that came is one with the new.
    others="$(git diff --name-only "$from" "$to" | grep -vxF "$(printf '%s\n' "${VERSION_FILES[@]}")" || true)"
    for file in "${VERSION_FILES[@]}"; do
        if [ "$file" = "$CHANGELOG" ]; then
            # For a final version the changelog is exactly what scripts/release-calling.sh makes of it: the version's
            # heading, once, straight below "Unreleased". Without it, or with it anywhere else, the release's lines
            # would stay under "Unreleased". A pre-release leaves the changelog as it was.
            if [[ $new != *-* ]]; then
                if ! git show "$from:$file" 2> /dev/null | grep -xF '## Unreleased' > /dev/null; then
                    others="${others:+$others
}$file, which has no \"## Unreleased\" heading for \"## $new\" to go below"
                    continue
                fi
                if diff -q \
                    <(git show "$from:$file" 2> /dev/null | awk -v heading="## $new" '{ print } $0 == "## Unreleased" && !done { print ""; print heading; done = 1 }') \
                    <(git show "$to:$file" 2> /dev/null) > /dev/null; then
                    continue
                fi
                others="${others:+$others
}$file, which should gain the heading \"## $new\" straight below \"## Unreleased\" and nothing else"
                continue
            fi
            git diff --quiet "$from" "$to" -- "$file" && continue
            others="${others:+$others
}$file, which a pre-release doesn't change"
            continue
        fi
        # The JSON files are compared as JSON with the version's own fields set aside: a line that reads
        # "version": "<the version>" could be any object's.
        case "$file" in *.json)
            if ! diff -q <(json_without_version "$from" "$file") <(json_without_version "$to" "$file") > /dev/null; then
                others="${others:+$others
}$file, in more than the version's fields"
            fi
            continue ;;
        esac
        # A doc changes in its version alone: each line that went comes back with the new version where the old was.
        # Only in the text that holds Calling's: Core's version, on the same line of a README, can be the same number.
        case "$file" in *.md)
            if ! diff -q <(git diff --unified=0 "$from" "$to" -- "$file" | awk '/^(---|\+\+\+) / { next } /^-/ { print substr($0, 2) }' | OLD="$(pin_in "$file" "$old")" NEW="$(pin_in "$file" "$new")" awk '
                    { out = ""; while ((i = index($0, ENVIRON["OLD"])) > 0) { out = out substr($0, 1, i - 1) ENVIRON["NEW"]; $0 = substr($0, i + length(ENVIRON["OLD"])) } print out $0 }') \
                <(git diff --unified=0 "$from" "$to" -- "$file" | awk '/^(---|\+\+\+) / { next } /^\+/ { print substr($0, 2) }') > /dev/null; then
                others="${others:+$others
}$file, in more than the version"
            fi
            continue ;;
        esac
        stray="$(git diff --unified=0 "$from" "$to" -- "$file" | awk -v old="$old" -v new="$new" '
            function version_line(line, version,    name, i) {
                sub(/^[[:space:]]+/, "", line); sub(/,?[[:space:]]*$/, "", line)
                if (line == "sdkVersion=" version) return 1
                # The two pins of the Compose demo.
                if (line == "id(\"com.lokalapps.sdk.calling.settings\") version \"" version "\"") return 1
                if (line == "calling-sdk = \"" version "\"") return 1
                names[1] = "version"; names[2] = "@lokal-dev/react-native-calling"
                for (i = 1; i <= 2; i++) if (line == "\"" names[i] "\": \"" version "\"") return 1
                return 0
            }
            /^(---|\+\+\+) / { next }
            /^-/ { if (!version_line(substr($0, 2), old)) print }
            /^\+/ { if (!version_line(substr($0, 2), new)) print }
        ')"
        [ -z "$stray" ] || others="${others:+$others
}$file, in lines that aren't the version's"
    done
    if [ -z "$others" ]; then
        check_pins "$to" "$old" "$new"
        return
    fi
    echo "This change sets Calling's version from $old to $new, and also changes $(grep -c . <<< "$others") other thing(s):"
    echo
    sed 's/^/  /' <<< "$others" | sed -n '1,10p'
    [ "$(grep -c . <<< "$others")" -le 10 ] || echo "  ... and $(($(grep -c . <<< "$others") - 10)) more"
    cat <<MESSAGE

Why this fails
  A version is set by releasing it, in a pull request that changes nothing but the version: the one
  scripts/release-calling.sh opens. That keeps each version to one commit, with nothing else in it.

How to pass: choose one
  1. You didn't mean to change the version:
         scripts/set-version.sh $old
  2. You want to release $new:
     merge this without the version change (the command above), then run
         scripts/release-calling.sh $new
  3. You mean to break the API:
     set the placeholder, not a version:
         scripts/set-version.sh $(next_line_version "$old")-dev

More: "The public API" in CONTRIBUTING.md.
MESSAGE
    return 1
}

if $each; then
    # Oldest first, along main: what each pull request merged as.
    previous=$base
    for commit in $(git rev-list --reverse --first-parent "$base..HEAD"); do
        check "$previous" "$commit" || { echo; echo "(in $(git log -1 --format='%h %s' "$commit"))"; exit 1; }
        previous=$commit
    done
else
    check "$base" HEAD || exit 1
fi
new="$(version_at HEAD)"
old="$(version_at "$base")"
if [ "$old" = "$new" ]; then
    echo "Calling's version is unchanged: ${new:-none}."
elif [ -z "$old" ] || [ -z "$new" ]; then
    echo "Calling's version is ${new:-not kept here}; $base has ${old:-none} to compare it with."
else
    echo "Calling's version goes from $old to $new, as a $([[ $new == *-dev ]] && echo "placeholder for a major release" || echo release) does."
fi
