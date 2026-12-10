#!/usr/bin/env bash
# 重新编译插件并打包为 dist/anchored-notes-<版本>.zip（可通过第一个参数指定输出文件名）
#
# 说明：
#   PrivateNotesEditorForm / TextBox / GonfigForm 是 IntelliJ GUI 表单（有 .form 文件），
#   需要 IDE 的表单编译器插入 $$$setupUI$$$ 代码，普通 javac 编译出的类构造时会 NPE。
#   命令行下没有可用的表单编译器，因此这三个类（含内部类）沿用 BASE_ZIP 中已插桩的版本。
#   如果这些 .java / .form 在 BASE_ZIP 构建之后被修改过，脚本会拒绝打包，此时请在 IDE 中构建。
#
# 依赖：IDE_LIB（IntelliJ 平台 jar 目录，默认 Android Studio）、GSON_JAR
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PLUGIN_XML="$ROOT/resources/META-INF/plugin.xml"
BASE_ZIP="${BASE_ZIP:-$ROOT/dist/private-notes-1.6.zip}"
IDE_LIB="${IDE_LIB:-/Applications/Android Studio.app/Contents/lib}"
GSON_JAR="${GSON_JAR:-$HOME/.gradle/caches/jars-9/14df41c52f6e9e076afe346ef222ab3b/gson-2.11.0.jar}"
FORMS="PrivateNotesEditorForm TextBox GonfigForm"
NAME="anchored-notes"
VERSION="$(sed -n 's:.*<version>\(.*\)</version>.*:\1:p' "$PLUGIN_XML" | head -1)"
OUT_ZIP="$ROOT/dist/${1:-$NAME-$VERSION.zip}"

# 0. 发布信息必须填写完整
if grep -n "TODO-" "$PLUGIN_XML" "$ROOT/NOTICE"; then
  echo "错误: plugin.xml / NOTICE 中还有 TODO- 占位符（插件 ID、作者信息），请先填写。" >&2
  exit 1
fi

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

# 1. 检查表单源码没有在 BASE_ZIP 之后被修改
for f in $FORMS; do
  for ext in java form; do
    file="$ROOT/src/com/theblind/privatenotes/ui/$f.$ext"
    if [[ "$file" -nt "$BASE_ZIP" ]]; then
      echo "错误: $file 在 $(basename "$BASE_ZIP") 之后被修改过，旧的插桩类已不可用，请在 IDE 中构建插件。" >&2
      exit 1
    fi
  done
done

# 2. 编译全部源码（Java 17）
unzip -q "$BASE_ZIP" -d "$WORK/base"
BASE_JAR="$(ls "$WORK"/base/*/lib/private-notes1.jar)"
HUTOOL_JAR="$(ls "$WORK"/base/*/lib/hutool-all-*.jar)"
CP="$(ls "$IDE_LIB"/*.jar | tr '\n' ':')$GSON_JAR:$HUTOOL_JAR"
mkdir -p "$WORK/classes"
javac --release 17 -nowarn -encoding UTF-8 -d "$WORK/classes" -cp "$CP" \
  $(find "$ROOT/src" -name "*.java") 2>&1 | grep -v "^注:" || true
test -f "$WORK/classes/com/theblind/privatenotes/core/util/LineTracker.class"

# 3. 以原 jar 为底（图标、uiDesigner 运行时），替换本项目的类和资源
mkdir -p "$WORK/jar"
unzip -q "$BASE_JAR" -d "$WORK/jar"
rm -rf "$WORK/jar/com/theblind"
cp -R "$WORK/classes/com/theblind" "$WORK/jar/com/"
cp -R "$ROOT/resources/." "$WORK/jar/"
rm -rf "$WORK/jar/lib"                      # hutool 作为独立 jar 放在插件 lib 目录，不重复打进来
cp "$ROOT/LICENSE" "$ROOT/NOTICE" "$WORK/jar/META-INF/"

# 4. 表单类换回已插桩的版本
for f in $FORMS; do
  rm -f "$WORK/jar/com/theblind/privatenotes/ui/$f.class" "$WORK/jar/com/theblind/privatenotes/ui/$f\$"*.class
  unzip -Z1 "$BASE_JAR" | grep -E "^com/theblind/privatenotes/ui/$f(\\\$[^/]*)?\.class$" | while read -r c; do
    unzip -q -o "$BASE_JAR" "$c" -d "$WORK/jar"
  done
  if ! javap -p -cp "$WORK/jar" "com.theblind.privatenotes.ui.$f" | grep -q 'setupUI'; then
    echo "错误: $f 缺少表单插桩代码" >&2
    exit 1
  fi
done

# 5. 组装 zip：<NAME>/lib/<NAME>.jar + 依赖
mkdir -p "$WORK/out/$NAME/lib"
(cd "$WORK/jar" && jar cfm "$WORK/out/$NAME/lib/$NAME.jar" META-INF/MANIFEST.MF .)
cp "$HUTOOL_JAR" "$WORK/out/$NAME/lib/"
mkdir -p "$(dirname "$OUT_ZIP")"
rm -f "$OUT_ZIP"
(cd "$WORK/out" && zip -q -r "$OUT_ZIP" "$NAME")
echo "已生成: $OUT_ZIP"
