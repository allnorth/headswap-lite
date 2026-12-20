#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
python3 -m venv .venv-headswap
.venv-headswap/bin/python -m pip install -r dev/requirements-test.txt 'mcp>=1,<2'
printf '%s\n' 'Android SDK (review license prompts):' 'sdkmanager "platforms;android-37.0" "build-tools;36.0.0"'
