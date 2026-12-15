#!/usr/bin/env bash
# Publish a signed Herdline prerelease to GitHub and update updates/latest.json on main.
# Usage: scripts/publish.sh VERSION NOTES_EN NOTES_ZH [QA_REASON]
set -euo pipefail
if [[ $# -lt 3 || $# -gt 4 ]]; then
  echo 'usage: scripts/publish.sh VERSION NOTES_EN NOTES_ZH [QA_REASON]' >&2
  exit 2
fi
ver=$1
notes_en=$2
notes_zh=$3
qa_reason=${4:-"Emulator-checked against a sandboxed herdr-core and a mock agent; no live-host QA"}

repo=$(git rev-parse --show-toplevel)
apk="$repo/app/build/outputs/apk/release/app-release.apk"
test -s "$apk" || { echo "Missing release APK: $apk" >&2; exit 1; }
test -s "$notes_en" || { echo "Missing English notes: $notes_en" >&2; exit 1; }
test -s "$notes_zh" || { echo "Missing Chinese notes: $notes_zh" >&2; exit 1; }

export ANDROID_HOME="${ANDROID_HOME:-$HOME/.local/share/mobile-trials/tools/android-sdk}"
out=$(mktemp -d /tmp/herdline-rel-XXXXXX)
trap 'rm -rf "$out"' EXIT

"$repo/scripts/release-manifest.sh" "$apk" "$out" "$notes_en" "$notes_zh" >/dev/null
jq --arg reason "$qa_reason" '.candidate.qa.reason = $reason' "$out/latest.json" > "$out/latest.json.tmp"
mv "$out/latest.json.tmp" "$out/latest.json"

head_sha=$(git -C "$repo" rev-parse HEAD)
branch=$(git -C "$repo" rev-parse --abbrev-ref HEAD)
tag="v$ver"
git -C "$repo" tag -f "$tag" "$head_sha"
git -C "$repo" push origin "$head_sha:refs/heads/$branch" "refs/tags/$tag"

gh release create "$tag" \
  "$out/herdline-$ver.apk" \
  "$out/latest.json" \
  --repo erikfrish/herdline \
  --prerelease \
  --title "$tag" \
  --notes-file "$notes_en"

# Update updates/latest.json on main via GitHub Contents API (single-file fast-forward).
cur_sha=$(gh api repos/erikfrish/herdline/contents/updates/latest.json --jq .sha)
b64=$(base64 -w0 "$out/latest.json")
gh api --method PUT repos/erikfrish/herdline/contents/updates/latest.json \
  -f message="chore(feed): publish $ver" \
  -f content="$b64" \
  -f sha="$cur_sha" \
  -f branch="main" >/dev/null

apk_sha=$(sha256sum "$out/herdline-$ver.apk" | cut -d' ' -f1)
printf 'PUBLISHED %s %s %s\n' "$ver" "$head_sha" "$apk_sha"
gh api repos/erikfrish/herdline/contents/updates/latest.json --jq .content | base64 -d | jq -c '{c:.candidate.versionName,code:.candidate.versionCode}'
