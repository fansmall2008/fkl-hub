#!/usr/bin/env bash
# ============================================================
#  fkl-hub 打包脚本（Linux）
#  Tomcat 式跨平台通用发行包：同一目录在 Windows 与 Linux 均可运行
#  （Windows 用 bin/fkl-hub.bat，Linux 用 bin/fkl-hub.sh）；
#  目标机需 Java 17+，或加 --with-runtime 内置本机平台运行时。
#  产物：
#    <fk-root>/distribution/fkl-hub/fkl-hub-0.1.0-universal/          解压即用目录
#    <fk-root>/distribution/fkl-hub/fkl-hub-0.1.0-universal.tar.gz
#  前置：FK 主程序工作目录（本仓库的上一级）已执行 mvn clean package 生成
#        target/webGamelistOper-2.1.jar
#  用法：./build-hub.sh [--skip-maven] [--with-runtime]
# ============================================================
set -euo pipefail

HUB_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FK_ROOT="$(cd "$HUB_DIR/.." && pwd)"
APP_NAME="fkl-hub"
APP_VERSION="0.1.0"
HUB_JAR="hub-app-${APP_VERSION}.jar"
FK_JAR="webGamelistOper-2.1.jar"
TARGET_DIR="$HUB_DIR/hub-app/target"
STAGE_ROOT="$HUB_DIR/target/universal"
STAGE_DIR="$STAGE_ROOT/$APP_NAME"
RUNTIME_DIR="$HUB_DIR/target/jlink-runtime"
DIST_DIR="$FK_ROOT/distribution/fkl-hub"
PKG_NAME="$APP_NAME-$APP_VERSION-universal"
OUT_DIR="$DIST_DIR/$PKG_NAME"
ARCHIVE="$DIST_DIR/$PKG_NAME.tar.gz"
ARCH_RAW="$(uname -m)"
case "$ARCH_RAW" in
    x86_64|amd64)  RT_ARCH="x64" ;;
    aarch64|arm64) RT_ARCH="arm64" ;;
    *)             RT_ARCH="$ARCH_RAW" ;;
esac

SKIP_MAVEN=0
WITH_RUNTIME=0
for arg in "$@"; do
    case "$arg" in
        --skip-maven)   SKIP_MAVEN=1 ;;
        --with-runtime) WITH_RUNTIME=1 ;;
        -h|--help)
            echo "用法：$(basename "$0") [--skip-maven] [--with-runtime]"
            echo "  --skip-maven    跳过 mvn clean package，复用已有 hub-app jar"
            echo "  --with-runtime  用 jlink 内置本机运行时（runtime/linux-$RT_ARCH）"
            exit 0
            ;;
        *)
            echo "[错误] 未知参数：$arg"
            exit 1
            ;;
    esac
done

MVN_CMD="${MVN_CMD:-mvn}"

echo
if [ "$SKIP_MAVEN" -eq 1 ]; then
    echo "[1/5] 跳过 Maven 编译"
else
    echo "[1/5] Maven 打包 fkl-hub..."
    "$MVN_CMD" -q -DskipTests -f "$HUB_DIR/pom.xml" clean package
fi

echo
echo "[2/5] 校验构建产物..."
if [ ! -f "$TARGET_DIR/$HUB_JAR" ]; then
    echo "[错误] 未找到 $TARGET_DIR/$HUB_JAR"
    exit 1
fi
if [ ! -f "$FK_ROOT/target/$FK_JAR" ]; then
    echo "[错误] 未找到 FK 主程序 $FK_ROOT/target/$FK_JAR，请先在 FK 工作目录执行 mvn clean package"
    exit 1
fi
if [ ! -f "$HUB_DIR/bin/fkl-hub.bat" ] || [ ! -f "$HUB_DIR/bin/fkl-hub.sh" ]; then
    echo "[错误] 未找到启动脚本 $HUB_DIR/bin/fkl-hub.bat 或 bin/fkl-hub.sh"
    exit 1
fi

echo
echo "[3/5] 组装通用发行包目录（app + bin + fk）..."
rm -rf "$STAGE_ROOT"
mkdir -p "$STAGE_DIR/app" "$STAGE_DIR/bin" \
    "$STAGE_DIR/fk/data/database" "$STAGE_DIR/fk/data/rom-db/metadat" \
    "$STAGE_DIR/fk/data/rom-db/rdb" "$STAGE_DIR/fk/data/input" \
    "$STAGE_DIR/fk/data/work" "$STAGE_DIR/fk/logs"
cp "$TARGET_DIR/$HUB_JAR" "$STAGE_DIR/app/"
cp "$HUB_DIR/bin/fkl-hub.bat" "$HUB_DIR/bin/fkl-hub.sh" "$STAGE_DIR/bin/"
# 兜底去 CR：即使工作区 checkout 出错也保证 .sh 为 LF
tr -d '\r' < "$HUB_DIR/bin/fkl-hub.sh" > "$STAGE_DIR/bin/fkl-hub.sh"
chmod +x "$STAGE_DIR/bin/fkl-hub.sh"
cp "$FK_ROOT/target/$FK_JAR" "$STAGE_DIR/fk/"
if [ -d "$FK_ROOT/data/rules" ]; then
    mkdir -p "$STAGE_DIR/fk/data/rules"
    cp -r "$FK_ROOT/data/rules/." "$STAGE_DIR/fk/data/rules/"
fi
if [ -d "$FK_ROOT/data/themes" ]; then
    mkdir -p "$STAGE_DIR/fk/data/themes"
    cp -r "$FK_ROOT/data/themes/." "$STAGE_DIR/fk/data/themes/"
fi
[ -f "$HUB_DIR/README.md" ] && cp "$HUB_DIR/README.md" "$STAGE_DIR/"
[ -f "$HUB_DIR/LICENSE" ] && cp "$HUB_DIR/LICENSE" "$STAGE_DIR/"

echo
if [ "$WITH_RUNTIME" -eq 1 ]; then
    echo "[4/5] jlink 生成内置运行时（linux-$RT_ARCH）..."
    JAVA_BIN=""
    if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/jlink" ]; then
        JAVA_BIN="$JAVA_HOME/bin"
    fi
    if [ -z "$JAVA_BIN" ] && command -v javac >/dev/null 2>&1; then
        JAVA_BIN="$(dirname "$(readlink -f "$(command -v javac)")")"
    fi
    if [ -z "$JAVA_BIN" ] || [ ! -x "$JAVA_BIN/jlink" ]; then
        echo "[错误] 未找到 JDK 17（需要 jlink），请设置 JAVA_HOME"
        exit 1
    fi
    rm -rf "$RUNTIME_DIR"
    "$JAVA_BIN/jlink" --add-modules ALL-MODULE-PATH --strip-debug --no-header-files --no-man-pages --compress=2 --output "$RUNTIME_DIR"
    mkdir -p "$STAGE_DIR/runtime"
    mv "$RUNTIME_DIR" "$STAGE_DIR/runtime/linux-$RT_ARCH"
else
    echo "[4/5] 跳过内置运行时（目标机需 Java 17+；加 --with-runtime 可内置 linux-$RT_ARCH 运行时）"
fi

echo
echo "[5/5] 输出到 distribution 并压缩 tar.gz..."
rm -rf "$OUT_DIR"
mkdir -p "$DIST_DIR"
cp -a "$STAGE_DIR" "$OUT_DIR"
rm -f "$ARCHIVE"
tar -czf "$ARCHIVE" -C "$DIST_DIR" "$PKG_NAME"

echo
echo "打包完成："
echo "  目录：$OUT_DIR"
echo "  压缩包：$ARCHIVE"
echo "  Windows 运行 bin/fkl-hub.bat，Linux 运行 bin/fkl-hub.sh（同一目录通用）"
