#!/usr/bin/env bash
# Pull Pelojack's workout library into :ride, at a pinned commit, and say what changed.
#
# The engine is code and is replaced by hand; the library is data, so keeping up with
# Jack's new classes is this script plus one readable diff. Workouts whose id starts with
# pb- are ours and are never touched, and a workout he removes upstream is reported but
# kept, because someone may already be riding it.
set -euo pipefail

PELOJACK_REPO="https://gitlab.com/jackwallner/pelojack"
# Bump on purpose. A build then carries a library that can be named by one commit.
PELOJACK_COMMIT="f109ae2d589761cbbee848759153fbe7d8b30bb0"

root=$(cd "$(dirname "$0")/.." && pwd)
assets="$root/ride/src/main/assets"
work=$(mktemp -d "${TMPDIR:-/tmp}/pelobreak-pelojack.XXXXXX")
trap 'rm -rf "$work"' EXIT

echo "Fetching Pelojack at ${PELOJACK_COMMIT:0:8}…"
curl -fsSL "$PELOJACK_REPO/-/archive/$PELOJACK_COMMIT/pelojack-$PELOJACK_COMMIT.tar.gz" |
    tar -xz -C "$work"
src="$work/pelojack-$PELOJACK_COMMIT/android/app/src/main/assets"
[ -d "$src/workouts" ] || { echo "no workouts in that archive; is the commit right?" >&2; exit 1; }

for dir in workouts programs; do
    echo
    echo "== $dir =="
    changed=0
    for file in "$src/$dir"/*.json; do
        name=$(basename "$file")
        case "$name" in
            pb-*) echo "ours, skipped: $name"; continue ;;
        esac
        if [ ! -f "$assets/$dir/$name" ]; then
            echo "new      $name"
            changed=1
        elif ! cmp -s "$file" "$assets/$dir/$name"; then
            echo "changed  $name"
            changed=1
        fi
        cp "$file" "$assets/$dir/$name"
    done
    for file in "$assets/$dir"/*.json; do
        name=$(basename "$file")
        case "$name" in pb-*) continue ;; esac
        [ -f "$src/$dir/$name" ] || echo "removed upstream, kept: $name"
    done
    [ "$changed" = 1 ] || echo "no changes"
done

workouts=$(find "$assets/workouts" -name '*.json' | wc -l | tr -d ' ')
ours=$(find "$assets/workouts" -name 'pb-*.json' | wc -l | tr -d ' ')

cat >"$assets/LIBRARY.md" <<EOF
# Where the class library comes from

The workout and program JSON in \`workouts/\` and \`programs/\` is Pelojack's, by Jack
Wallner, used under the MIT licence (see \`ride/NOTICE\`). Workouts whose id starts with
\`pb-\` are PeloBreak's own and are never touched by \`scripts/sync-workouts.sh\`.

- source: $PELOJACK_REPO
- commit: \`$PELOJACK_COMMIT\`
- synced: $(date +%Y-%m-%d)
- workouts: $workouts ($ours ours)
EOF

echo
echo "Wrote ride/src/main/assets/LIBRARY.md — run :ride:testDebugUnitTest to check the library."
