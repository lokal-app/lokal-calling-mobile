# shellcheck shell=bash
# How Calling's versions are ordered. scripts/check-version-change.sh and scripts/release-calling.sh source this.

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
