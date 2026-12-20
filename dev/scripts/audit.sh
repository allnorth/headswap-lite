#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
rg -n -i 'kadb|adb shell|NotificationListener|REQUEST_INSTALL_PACKAGES|READ_CONTACTS|READ_CALL_LOG|https?://|debug_tcp|exported=' android/app/src || test "$?" = 1
