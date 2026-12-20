#!/bin/bash
# Run the whole campaign film, or pass --check to inspect both existing MP4s.
set -eu
src=$(cd "$(dirname "$0")" && pwd)
cd "$src/../../../../.."
out=output/marketing/3.3.0-1.0.0/film
mkdir -p "$out" "$out/preview" "$out/work"

if [ -e "$out/pause" ]; then
    echo "Camera paused for a benchmark. Remove $out/pause to resume." >&2
    exit 1
fi
xcrun swiftc -swift-version 5 -O -whole-module-optimization "$src"/*.swift -o "$out/work/studio" >"$out/work/swift.log" 2>&1 || {
    cat "$out/work/swift.log" >&2
    exit 1
}
studio="$out/work/studio"
if [ "$#" = 1 ] && [ "$1" = "--check" ]; then
    "$studio" "$out" "$src" --check
    "$studio" "$out" "$src" --no-versions --check
    exit
fi

node "$src/assets.cjs" "$out"
py=python3
if [ -x "$HOME/anaconda3/bin/python" ]; then py="$HOME/anaconda3/bin/python"; fi
if [ -n "${FILM_PYTHON:-}" ]; then py="$FILM_PYTHON"; fi
OPENBLAS_NUM_THREADS=1 "$py" "$src/score.py" "$out"
"$studio" "$out" "$src" --cover
"$studio" "$out" "$src" --movie --check
"$studio" "$out" "$src" --no-versions --movie --check
(cd "$out" && shasum -a 256 跨年杯-3D操作.mp4 跨年杯-小红书.mp4 跨年杯-封面.png > SHA256SUMS)
