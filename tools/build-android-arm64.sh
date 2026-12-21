#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
AAPT2="${AAPT2:-$PWD/tools/aapt2}"
[[ -x "$AAPT2" ]] || { echo "请设置 AAPT2 为可执行的资源编译器或包装脚本"; exit 1; }
exec ./gradlew --no-daemon --max-workers=2 -Pandroid.aapt2FromMavenOverride="$AAPT2" "$@"
