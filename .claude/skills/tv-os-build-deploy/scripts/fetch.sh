#!/bin/zsh
# fetch.sh <run id> <new folder>: wait for a build, show what failed, download the preview APK. Run it from the repo.
gh=$(command -v gh || ls -d ~/.local/gh/*/bin/gh(N) | tail -1)
[ -n "$1" ] && [ -n "$2" ] || { echo "usage: fetch.sh <run id> <new folder>"; exit 2; }
[ -e "$2/app-debug.apk" ] && { echo "$2 already holds an APK: use a new folder"; exit 2; }
$gh run watch "$1" --exit-status >/dev/null 2>&1; r=$?
echo "build exit $r"
# Tests can fail in a green build, so the whole log is searched, not only failed steps.
$gh run view "$1" --log 2>/dev/null | sed 's/.*Z //' | grep -E "^e: |> .* FAILED|AssertionError|BUILD FAILED|tests completed" | head -40
[ $r = 0 ] || exit $r
mkdir -p "$2" && $gh run download "$1" -n preview-apk -D "$2" && ls -la "$2"
