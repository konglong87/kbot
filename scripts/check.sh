#!/usr/bin/env bash
# 合并前必须通过：全部单元测试 + 打出 debug 包。
set -euo pipefail
cd "$(dirname "$0")/.."

if [[ -z "${JAVA_HOME:-}" ]]; then
  for c in "$HOME/Library/Java/JavaVirtualMachines/jdk-17.0.21+9/Contents/Home" /usr/lib/jvm/java-17-openjdk*; do
    if [[ -x "$c/bin/java" ]]; then export JAVA_HOME="$c"; break; fi
  done
fi
if [[ ! -f local.properties && -d "$HOME/Library/Android/sdk" ]]; then
  echo "sdk.dir=$HOME/Library/Android/sdk" > local.properties
fi

./gradlew --console=plain :core:test testDebugUnitTest assembleDebug "$@"
echo "check.sh 通过"
