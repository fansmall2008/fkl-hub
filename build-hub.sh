#!/usr/bin/env bash
# ============================================================
#  fkl-hub 打包脚本（Linux）
#  产物（自带 JDK 运行时，用户无需安装 Java）：
#    <fk-root>/distribution/fkl-hub/fkl-hub/                      解压即用目录
#    <fk-root>/distribution/fkl-hub/fkl-hub-0.1.0-linux-x64.tar.gz
#  前置：FK 主程序工作目录（本仓库的上一级）已执行 mvn clean package 生成
#        target/webGamelistOper-2.1.jar
#  注意：jpackage 只能打本机平台，Linux 包需在 Linux 上执行本脚本
#  用法：./build-hub.sh [--skip-maven]
# ============================================================
set -euo pipefail

HUB_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FK_ROOT="$(cd "$HUB_DIR/.." && pwd)"
APP_NAME="fkl-hub"
APP_VERSION="0.1.0"
HUB_JAR="hub-app-${APP_VERSION}.jar"
FK_JAR="webGamelistOper-2.1.jar"
TARGET_DIR="$HUB_DIR/hub-app/target"
RUNTIME_DIR="$HUB_DIR/target/jlink-runtime"
JPACKAGE_INPUT="$HUB_DIR/target/jpackage-input"
DIST_DIR="$FK_ROOT/distribution/fkl-hub"
OUT_DIR="$DIST_DIR/$APP_NAME"
ARCH="$(uname -m)"

# ---- 定位 JDK 17（需要 jpackage / jlink）----
JAVA_BIN=""
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/jpackage" ]; then
    JAVA_BIN="$JAVA_HOME/bin"
fi
if [ -z "$JAVA_BIN" ] && command -v javac >/dev/null 2>&1; then
    JAVA_BIN="$(dirname "$(readlink -f "$(command -v javac)")")"
fi
if [ -z "$JAVA_BIN" ] || [ ! -x "$JAVA_BIN/jpackage" ]; then
    echo "[错误] 未找到 JDK 17（需要 jpackage/jlink），请设置 JAVA_HOME"
    exit 1
fi
echo "[信息] JDK: $JAVA_BIN"

# ---- 定位 Maven ----
MVN_CMD="${MVN_CMD:-mvn}"

echo
if [ "${1:-}" = "--skip-maven" ]; then
    echo "[1/5] 跳过 Maven 编译"
else
    echo "[1/5] Maven 打包 fkl-hub..."
    "$MVN_CMD" -q -DskipTests -f "$HUB_DIR/pom.xml" clean package
fi
if [ ! -f "$TARGET_DIR/$HUB_JAR" ]; then
    echo "[错误] 未找到 $TARGET_DIR/$HUB_JAR"
    exit 1
fi
if [ ! -f "$FK_ROOT/target/$FK_JAR" ]; then
    echo "[错误] 未找到 FK 主程序 $FK_ROOT/target/$FK_JAR，请先在 FK 工作目录执行 mvn clean package"
    exit 1
fi

echo
echo "[2/5] jlink 生成内置运行时（含 java 启动器，供 hub 与 FK 共用）..."
rm -rf "$RUNTIME_DIR"
"$JAVA_BIN/jlink" --add-modules ALL-MODULE-PATH --strip-debug --no-header-files --no-man-pages --compress=2 --output "$RUNTIME_DIR"

echo
echo "[3/5] jpackage 生成自包含程序目录..."
rm -rf "$OUT_DIR" "$JPACKAGE_INPUT"
mkdir -p "$DIST_DIR" "$JPACKAGE_INPUT"
cp "$TARGET_DIR/$HUB_JAR" "$JPACKAGE_INPUT/"
"$JAVA_BIN/jpackage" --type app-image --name "$APP_NAME" --app-version "$APP_VERSION" --vendor "Frontend-Killer" --input "$JPACKAGE_INPUT" --main-jar "$HUB_JAR" --main-class com.gamelist.guardian.GuardianApp --runtime-image "$RUNTIME_DIR" --icon "$HUB_DIR/hub-app/packaging/guardian.png" --java-options "-Dfile.encoding=UTF-8" --dest "$DIST_DIR"

echo
echo "[4/5] 组装 fk 子目录（FK 主程序 + 默认规则/主题 + 空数据骨架）..."
FK_DIR="$OUT_DIR/fk"
mkdir -p "$FK_DIR/data/database" "$FK_DIR/data/rom-db/metadat" "$FK_DIR/data/rom-db/rdb" "$FK_DIR/data/input" "$FK_DIR/data/work" "$FK_DIR/logs"
cp "$FK_ROOT/target/$FK_JAR" "$FK_DIR/"
[ -d "$FK_ROOT/data/rules" ] && cp -r "$FK_ROOT/data/rules/." "$FK_DIR/data/rules/"
[ -d "$FK_ROOT/data/themes" ] && cp -r "$FK_ROOT/data/themes/." "$FK_DIR/data/themes/"
# 可执行位（jpackage app-image 已设置，这里兜底）
chmod +x "$OUT_DIR/bin/$APP_NAME" 2>/dev/null || true

echo
echo "[5/5] 压缩 tar.gz..."
rm -f "$DIST_DIR/$APP_NAME-$APP_VERSION-linux-$ARCH.tar.gz"
tar -czf "$DIST_DIR/$APP_NAME-$APP_VERSION-linux-$ARCH.tar.gz" -C "$DIST_DIR" "$APP_NAME"

echo
echo "打包完成："
echo "  目录：$OUT_DIR"
echo "  压缩包：$DIST_DIR/$APP_NAME-$APP_VERSION-$ARCH.tar.gz"
