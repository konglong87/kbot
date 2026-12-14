#!/usr/bin/env bash
# 打发布包。对外发的只能是这里打出来的 release 包，不要发 debug 包。
#
# 需要的环境变量（密钥库和口令都不进仓库）：
#   KBOT_KEYSTORE_FILE      密钥库文件的绝对路径
#   KBOT_KEYSTORE_PASSWORD  密钥库口令
#   KBOT_KEY_ALIAS          密钥别名
#   KBOT_KEY_PASSWORD       密钥口令
# 产物：build/dist/kbot-<版本>.apk
set -euo pipefail
cd "$(dirname "$0")/.."

for v in KBOT_KEYSTORE_FILE KBOT_KEYSTORE_PASSWORD KBOT_KEY_ALIAS KBOT_KEY_PASSWORD; do
  if [[ -z "${!v:-}" ]]; then echo "缺少环境变量 $v，不打发布包" >&2; exit 1; fi
done
if [[ ! -f "$KBOT_KEYSTORE_FILE" ]]; then echo "找不到密钥库 $KBOT_KEYSTORE_FILE" >&2; exit 1; fi

./scripts/check.sh
./gradlew --console=plain -q :app:assembleRelease

SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
TOOLS="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
APK=app/build/outputs/apk/release/app-release.apk
[[ -f "$APK" ]] || { echo "没有生成 $APK（签名没配上？）" >&2; exit 1; }

# 1. 必须签了名
"$TOOLS/apksigner" verify "$APK" >/dev/null || { echo "发布包签名校验失败" >&2; exit 1; }
# 2. 不能是可调试的
if "$TOOLS/aapt2" dump badging "$APK" | grep -q "application-debuggable"; then
  echo "发布包是可调试的，停止" >&2; exit 1
fi
# 3. 不能带任何 debug 源集里的组件
if "$TOOLS/aapt2" dump xmltree --file AndroidManifest.xml "$APK" | grep -qE "DebugReceiver|DebugActivity|DebugClipboard"; then
  echo "发布包里混进了调试组件，停止" >&2; exit 1
fi

VERSION="$(grep -m1 'versionName = ' app/build.gradle.kts | sed -E 's/.*"(.*)".*/\1/')"
mkdir -p build/dist
cp "$APK" "build/dist/kbot-$VERSION.apk"
echo "发布包：build/dist/kbot-$VERSION.apk（已签名、不可调试、不含调试组件）"
