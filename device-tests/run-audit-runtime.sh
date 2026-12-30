#!/usr/bin/env bash
set -euo pipefail
case "$1" in
 recents) python3 device-tests/recents-runtime.py ;;
 saf) python3 device-tests/saf-runtime.py ;;
 install) mkdir -p "$RUNNER_TEMP/install-results"; bash device-tests/install-runtime-smoke.sh 2>&1 | tee "$RUNNER_TEMP/install-results/output.log" ;;
esac
