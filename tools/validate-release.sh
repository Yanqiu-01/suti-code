#!/usr/bin/env bash
# Host tests and APK verification. GUI tests have a separate configuration from the shipped APK.
set -euo pipefail
cd "$(dirname "$0")/.."
logs=build-logs/v1
mkdir -p "$logs"
run(){ local log="$1"; shift; "$@" 2>&1 | tee "$logs/$log.log"; }
run final-tests ./gradlew --offline --max-workers=1 --continue -PguiTests=true :core:test :app:testDebugUnitTest
run final-build ./gradlew --offline --max-workers=1 :core:verifyLocalImage :app:assembleDebug :app:lintDebug
for tool in run-runner-tests verify-storage verify-local-runtime verify-minimal-runtime verify-runtime-selfcheck test-dex-strings; do
 run "$tool" python3 "tools/$tool.py"
done
run apk bash tools/verify-apk.sh
python3 tools/package-release.py --check-only
