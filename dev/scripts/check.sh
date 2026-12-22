#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
python="${PYTHON:-$PWD/.venv-headswap/bin/python}"
# Only the JVM and Python test loaders read this directory. Never use APK assets.
fixtures=$(mktemp -d)
trap 'rm -rf -- "$fixtures"' EXIT
export HEADSWAP_TEST_CERTS="$fixtures"
for profile in jvc hur; do
    mkdir "$fixtures/$profile"
    openssl genrsa -traditional -out "$fixtures/$profile/key.pem" 2048
    openssl req -new -x509 -days 1 -subj "/CN=offline-$profile" \
        -key "$fixtures/$profile/key.pem" -out "$fixtures/$profile/cert.pem"
done

protocol() {
    "$python" pc-headunit/carlife_hu.py --help >/dev/null &&
    "$python" -c 'import numpy, cv2' &&
    "$python" -m pytest -q -rs pc-headunit/tests tools
}
android() (
    cd android || exit 1
    local tasks=(:app:assembleDebug :app:assembleSmoke :app:testDebugUnitTest)
    if [[ ${1:-} != build ]]; then tasks+=(:app:lintDebug); fi
    bash gradlew --no-watch-fs --continue "${tasks[@]}" || return 1
    python3 ../tools/test_lite.py app/build/intermediates/merged_manifest/{debug/processDebugMainManifest,smoke/processSmokeMainManifest}/AndroidManifest.xml
)
case "${1:-all}" in
    android) android ;;
    build) android build ;;
    protocol) protocol ;;
    all)
        status=0
        protocol || status=1
        android || status=1
        exit "$status" ;;
    *) echo "Usage: bash dev/scripts/check.sh [protocol|android|build|all]" >&2; exit 2 ;;
esac
