#!/usr/bin/env bash
# 编译并运行全部单元 / 回归测试（不依赖 Gradle / JUnit）
#
# 依赖：
#   IDE_LIB     IntelliJ 平台 jar 所在目录（默认 Android Studio）
#   GSON_JAR    gson（默认取本机 Gradle 缓存中的 2.11.0）
#   HUTOOL_JAR  hutool-all 5.7.13（默认取 resources/lib/ 下的，其次从 dist/ 的旧插件包里解出）
#   KOTLIN_JAR  kotlin-stdlib（默认取本机 Gradle 缓存中的 2.1.0）
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
IDE_LIB="${IDE_LIB:-/Applications/Android Studio.app/Contents/lib}"
GSON_JAR="${GSON_JAR:-$HOME/.gradle/caches/jars-9/14df41c52f6e9e076afe346ef222ab3b/gson-2.11.0.jar}"
KOTLIN_JAR="${KOTLIN_JAR:-$HOME/.gradle/caches/jars-9/6047bdf9a586e8c8034628fbf85ecb61/kotlin-stdlib-2.1.0.jar}"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

if [[ -z "${HUTOOL_JAR:-}" ]]; then
  if [[ -f "$ROOT/resources/lib/hutool-all-5.7.13.jar" ]]; then
    HUTOOL_JAR="$ROOT/resources/lib/hutool-all-5.7.13.jar"
  elif [[ -f "$ROOT/dist/private-notes-1.6.zip" ]]; then
    HUTOOL_JAR="$WORK/hutool-all.jar"
    unzip -p "$ROOT/dist/private-notes-1.6.zip" private-notes1/lib/hutool-all-5.7.13.jar > "$HUTOOL_JAR"
  else
    echo "找不到 hutool-all。请从 Maven Central 下载 cn.hutool:hutool-all:5.7.13，放到 resources/lib/，或用 HUTOOL_JAR 指定路径。" >&2
    exit 2
  fi
fi

IDE_CP="$(ls "$IDE_LIB"/*.jar | tr '\n' ':')"
CP="$IDE_CP$GSON_JAR:$HUTOOL_JAR:$KOTLIN_JAR"
OUT="$WORK/classes"
mkdir -p "$OUT"

javac -nowarn -encoding UTF-8 -d "$OUT" -cp "$CP" -sourcepath "$ROOT/src" \
  "$ROOT/test/com/theblind/privatenotes/core/util/LineTrackerTest.java" \
  "$ROOT/test/com/theblind/privatenotes/core/service/impl/BranchSwitchHarness.java" \
  "$ROOT/test/com/theblind/privatenotes/core/service/impl/NoteFileServiceImplTest.java" 2>&1 | grep -v "^注:" || true

status=0
run() {
  echo "### $1"
  java -Dfile.encoding=UTF-8 -cp "$OUT:$CP" "$1" || status=1
  echo
}
run com.theblind.privatenotes.core.util.LineTrackerTest
run com.theblind.privatenotes.core.service.impl.NoteFileServiceImplTest
exit $status
