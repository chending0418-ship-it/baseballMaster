#!/bin/bash
set -eu
dir=$(cd "$(dirname "$0")" && pwd)
engine="$dir/../film"
cd "$dir/../../../../.."
out=output/marketing/tournament-330
mkdir -p "$out/work" "$out/preview"
case "${1:-all}" in
 build|all)
    node "$dir/art.cjs"
    xcrun swiftc -O -whole-module-optimization -swift-version 5 "$engine"/{Camera,Meshes,Movie,Inspect}.swift "$dir"/*.swift -o "$out/work/studio" > "$out/work/build.log" 2>&1 || { tail -48 "$out/work/build.log";exit 1; }
    "$out/work/studio" "$out" "$engine" --cover
    if [ "${1:-all}" = build ];then exit;fi ;;
 show)
    shift;exec "$out/work/studio" "$out" "$engine" "$@" ;;
esac
py="${FILM_PYTHON:-$HOME/anaconda3/bin/python}"
for app in wechat xhs;do
    flag=''
    if [ "$app" = xhs ]; then flag=--xhs;fi
    OPENBLAS_NUM_THREADS=1 "$py" "$dir/music.py" "$out" "$app"
    "$out/work/studio" "$out" "$engine" $flag --movie --check
done
