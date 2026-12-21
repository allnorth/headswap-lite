#!/usr/bin/env bash
# Hardware stand. Run only on an approved test phone.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(dirname "$here")
pkg=com.yegorkapomidorka.headswap.smoke
apk="$root/android/app/build/outputs/apk/smoke/app-smoke.apk"
build=false
prepare=false
view=(--view)
hu=honda
duration=3600
size=
out="$here/out/stand-$(date +%Y%m%d-%H%M%S)-$$"
while (($#)); do
    case "$1" in
        --help|-h)
            echo "Usage: stand.sh [--build] [--prepare-only] [--hu honda|mazda] [--size WxH] [--duration seconds] [--out dir] [--web|--no-view] [-- emulator options]"
            exit 0 ;;
        --build) build=true ;;
        --prepare-only) prepare=true ;;
        --hu) hu=${2:?Missing profile}; shift ;;
        --size) size=${2:?Missing size}; shift ;;
        --duration) duration=${2:?Missing duration}; shift ;;
        --out) out=${2:?Missing directory}; shift ;;
        --web) view=(--web) ;;
        --no-view) view=() ;;
        --) shift; break ;;
        *) echo "Unknown option: $1" >&2; exit 2 ;;
    esac
    shift
done
case "$hu" in
    honda) size=${size:-1280x720} ;;
    mazda) size=${size:-1728x648} ;;
    *) echo "Unsupported HU profile: $hu" >&2; exit 2 ;;
esac
[[ $duration =~ ^[1-9][0-9]*$ && $size =~ ^[1-9][0-9]*x[1-9][0-9]*$ ]] || exit 2
python=${PYTHON:-"$root/.venv-headswap/bin/python"}
if ! "$prepare"; then
    [[ -x "$python" ]] || python=python3
    "$python" "$here/carlife_hu.py" --help >/dev/null
fi
[[ $(adb get-state) == device ]] || { echo "Connect one authorized test phone" >&2; exit 1; }
if "$build" || [[ ! -s $apk ]]; then
    (cd "$root/android" && bash gradlew :app:assembleSmoke)
    build=true
fi
if "$build" || ! adb shell pm path "$pkg" | grep -q '^package:'; then
    adb install -r "$apk"
fi
adb shell am force-stop "$pkg"
adb reverse tcp:7240 tcp:7240
if "$prepare"; then exit 0; fi

mkdir -p "$out"
log="$out/carlife_hu.log"
: >"$log"
pid=
cleanup() {
    if [[ -n $pid ]]; then
        kill "$pid" 2>/dev/null || true
        wait "$pid" 2>/dev/null || true
    fi
    adb reverse --remove tcp:7240 || true
}
trap cleanup EXIT
"$python" "$here/carlife_hu.py" --duration "$duration" --out "$out" --size "$size" --hu "$hu" "${view[@]}" "$@" &
pid=$!
# Readiness via log only. A probe connection would consume the emulator session.
for ((i=0; i<150; i++)); do
    if grep -q 'listening on .*:7240' "$log"; then break; fi
    kill -0 "$pid" 2>/dev/null || { echo "Emulator stopped before listening" >&2; exit 1; }
    sleep 0.1
done
grep -q 'listening on .*:7240' "$log" || { echo "Emulator startup timeout" >&2; exit 1; }
adb shell am start-foreground-service -n "$pkg/com.yegorkapomidorka.headswap.BridgeService" --ei debug_tcp 7240
status=0
wait "$pid" || status=$?
pid=
dir="/sdcard/Android/data/$pkg/files"
latest=$(adb shell ls -t "$dir/" 2>/dev/null | tr -d '\r' | sed -n '1p') || latest=
if [[ $latest == *.log && $latest != */* ]]; then
    adb pull "$dir/$latest" "$out/phone.log" || true
fi
echo "Stand output: $out"
exit "$status"
