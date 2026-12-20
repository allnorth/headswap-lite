#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
python="${PYTHON:-$PWD/.venv-headswap/bin/python}"
protocol() {
    "$python" pc-headunit/carlife_hu.py --help >/dev/null &&
    "$python" -c 'import numpy, cv2' &&
    "$python" -m pytest -q -rs pc-headunit/tests tools
}
android() (
    cd android || exit 1
    bash gradlew --continue :app:assembleDebug :app:assembleSmoke :app:testDebugUnitTest :app:lintDebug
)
case "${1:-all}" in
    android) android ;;
    protocol) protocol ;;
    all)
        status=0
        protocol || status=1
        android || status=1
        exit "$status" ;;
    *) echo "Usage: bash dev/scripts/check.sh [protocol|android|all]" >&2; exit 2 ;;
esac
