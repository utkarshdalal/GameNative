#!/usr/bin/env bash
# Checks the graphics driver archives that ship to the container:
#   1. no library in app/src/legacy/assets/graphics_driver/*.tzst depends on libandroid.so. A game
#      process cannot load it on Samsung and Xiaomi devices: its system dependencies bind to
#      container libraries of the same name and fail to link.
#   2. each wrapper archive named in graphics_driver_download.json is on the download server and
#      is the same file as the legacy asset.
# Needs zstd, tar, curl and readelf (or READELF set to llvm-readelf).
set -euo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ASSETS="$REPO/app/src/legacy/assets/graphics_driver"
MANIFEST="$REPO/app/src/main/assets/graphics_driver_download.json"
READELF="${READELF:-readelf}"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
failed=0

for archive in "$ASSETS"/*.tzst; do
    id="$(basename "$archive" .tzst)"
    mkdir -p "$WORK/$id"
    zstd -dc "$archive" | tar -xf - -C "$WORK/$id"
    while IFS= read -r lib; do
        if "$READELF" -d "$lib" 2>/dev/null | grep -q 'NEEDED.*\[libandroid\.so\]'; then
            echo "$id.tzst: ${lib#"$WORK/$id/"} depends on libandroid.so" >&2
            failed=1
        fi
    done < <(find "$WORK/$id" -type f -name '*.so*')
done

for id in wrapper wrapper-v2 wrapper-gamenative wrapper-legacy wrapper-leegao; do
    url="$(grep -o "https://[^\"]*/graphics_driver/$id-[0-9.]*\.tzst" "$MANIFEST" || true)"
    if [ -z "$url" ]; then
        echo "graphics_driver_download.json has no dated archive for $id" >&2
        failed=1
        continue
    fi
    if ! curl -fsSL -o "$WORK/$id.remote" "$url"; then
        echo "$url is not on the download server" >&2
        failed=1
        continue
    fi
    if ! cmp -s "$WORK/$id.remote" "$ASSETS/$id.tzst"; then
        echo "$url differs from the legacy asset $id.tzst" >&2
        failed=1
    fi
done

[ "$failed" = 0 ] && echo "Graphics driver archives: no libandroid.so dependency, manifest and legacy assets match"
exit "$failed"
