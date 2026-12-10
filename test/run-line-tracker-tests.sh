#!/usr/bin/env bash
# 编译并运行 LineTracker 单元测试（不依赖 Gradle / JUnit）
#
# LineTracker 使用 IntelliJ 平台内部的 com.intellij.util.diff.Diff，
# 因此需要 IDE 安装目录中的 jar。默认使用 Android Studio，可通过环境变量 IDE_LIB 覆盖：
#   IDE_LIB="/Applications/IntelliJ IDEA.app/Contents/lib" ./test/run-line-tracker-tests.sh
# kotlin-stdlib 从 KOTLIN_JAR 指定的路径读取（默认为本机 Gradle 缓存中的 2.1.0）。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
IDE_LIB="${IDE_LIB:-/Applications/Android Studio.app/Contents/lib}"
KOTLIN_JAR="${KOTLIN_JAR:-$HOME/.gradle/caches/jars-9/6047bdf9a586e8c8034628fbf85ecb61/kotlin-stdlib-2.1.0.jar}"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

DIFF_JAR="$IDE_LIB/intellij.platform.diff.jar"
UTIL_JAR="$IDE_LIB/util-8.jar"
CP="$DIFF_JAR:$UTIL_JAR:$KOTLIN_JAR"

for f in "$DIFF_JAR" "$UTIL_JAR" "$KOTLIN_JAR"; do
  if [[ ! -f "$f" ]]; then
    echo "找不到依赖: $f" >&2
    exit 2
  fi
done

javac -encoding UTF-8 -d "$OUT" -cp "$CP" \
  "$ROOT/src/com/theblind/privatenotes/core/util/LineTracker.java" \
  "$ROOT/src/com/theblind/privatenotes/core/NoteFile.java" \
  "$ROOT/test/com/theblind/privatenotes/core/util/LineTrackerTest.java"

java -Dfile.encoding=UTF-8 -cp "$OUT:$CP" com.theblind.privatenotes.core.util.LineTrackerTest
