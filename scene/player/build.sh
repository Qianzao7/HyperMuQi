#!/usr/bin/env bash
# 编译场景播放器（StarfallPlayer / StarfallRenderer / StyleStore / StyleProvider 等），
# 产出 scene/player/build/dex/classes.dex；随后由 tools/build_scene_apk.sh 打进容器 APK 的 classes3.dex。
#
# 依赖：JDK（javac）、Android SDK build-tools（d8）、android.jar。
# 可用环境变量覆盖：ANDROID_JAR、D8、JAVAC
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ANDROID_JAR="${ANDROID_JAR:-/opt/android-sdk/android-35/android.jar}"
if [ -z "${D8:-}" ]; then
  for c in /opt/android-sdk/android-15/d8 "$(command -v d8 || true)" /opt/android-sdk/build-tools/*/d8; do
    [ -x "$c" ] && { D8="$c"; break; }
  done
fi
JAVAC="${JAVAC:-javac}"
[[ -f "$ANDROID_JAR" ]] || { echo "找不到 android.jar: $ANDROID_JAR（设 ANDROID_JAR=...）"; exit 1; }
[[ -n "${D8:-}" && -x "$D8" ]] || { echo "找不到 d8（设 D8=/path/to/d8）"; exit 1; }

BUILD="$HERE/build"
rm -rf "$BUILD/classes" "$BUILD/dex" "$BUILD/stub"
mkdir -p "$BUILD/classes" "$BUILD/dex" "$BUILD/stub/classes"

echo "==> [1/3] 编译 FilamentPlayer 编译期桩（不打进 dex）"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -Xlint:-options \
  -classpath "$ANDROID_JAR" -d "$BUILD/stub/classes" \
  "$HERE/stub/com/xiaomi/filamentplayer/FilamentPlayer.java"
(cd "$BUILD/stub/classes" && jar cf "$BUILD/filament-stub.jar" .)

echo "==> [2/3] 编译播放器源码"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -Xlint:-options \
  -classpath "$ANDROID_JAR:$BUILD/filament-stub.jar" -d "$BUILD/classes" \
  $(find "$HERE/src" -name '*.java')

echo "==> [3/3] d8 → classes.dex"
"$D8" --release --lib "$ANDROID_JAR" --min-api 26 --output "$BUILD/dex" \
  $(find "$BUILD/classes" -name '*.class')

echo
echo "完成：$BUILD/dex/classes.dex"
ls -lh "$BUILD/dex/classes.dex"
