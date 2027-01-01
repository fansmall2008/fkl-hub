#!/usr/bin/env bash
# ============================================================
#  fkl-hub GitHub Release 发布脚本（Linux）
#  用法：./release-hub.sh <版本号> [--skip-build] [--notes-file 文件] [--prerelease] [--draft]
#  示例：./release-hub.sh 0.2.0
#        ./release-hub.sh v0.2.0 --notes-file docs/release-0.2.0.md --draft
#  步骤：
#    1. 校验版本号在 pom.xml、三个模块 pom、GuardianApp.java、HubInfo.java、
#       build-hub.bat、build-hub.sh 共 8 处保持一致
#    2. 默认调用 build-hub.sh 重新打包（--skip-build 跳过）
#    3. 通过 gh CLI 在 fansmall2008/fkl-hub 创建 GitHub Release v<版本号>
#       （已存在则向该 Release 上传安装包，同名资产不会被覆盖），
#       上传 fkl-hub-<版本号>-universal.tar.gz（Tomcat 式跨平台通用包）
#  前置：
#    - 已安装并登录 gh CLI（gh auth login）
#    - 本地提交已推送到 origin（Release 会基于远端默认分支打 tag）
# ============================================================
set -euo pipefail

HUB_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FK_ROOT="$(cd "$HUB_DIR/.." && pwd)"
HUB_REPO="fansmall2008/fkl-hub"
APP_NAME="fkl-hub"

VERSION=""
SKIP_BUILD=0
NOTES_FILE=""
EXTRA_FLAGS=()
ARCH="$(uname -m)"
ORIG_PWD="$(pwd)"

usage() {
    cat <<EOF
用法：$(basename "$0") <版本号> [--skip-build] [--notes-file 文件] [--prerelease] [--draft]
  <版本号>        要发布的版本号，例如 0.2.0 或 v0.2.0（前导 v 会自动去掉）
  --skip-build    跳过 build-hub.sh，直接使用已有安装包
  --notes-file    指定更新说明文件（默认使用 GitHub 自动生成的说明）
  --prerelease    标记为预发布版本
  --draft         创建为草稿（不立即公开）
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        --skip-build)
            SKIP_BUILD=1
            shift
            ;;
        --prerelease)
            EXTRA_FLAGS+=(--prerelease)
            shift
            ;;
        --draft)
            EXTRA_FLAGS+=(--draft)
            shift
            ;;
        --notes-file)
            if [ $# -lt 2 ] || [ -z "$2" ]; then
                echo "[错误] --notes-file 需要一个文件路径参数"
                exit 1
            fi
            NOTES_FILE="$2"
            shift 2
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        -*)
            echo "[错误] 未知参数：$1"
            usage
            exit 1
            ;;
        *)
            if [ -n "$VERSION" ]; then
                echo "[错误] 多余的参数：$1"
                usage
                exit 1
            fi
            VERSION="$1"
            shift
            ;;
    esac
done

if [ -z "$VERSION" ]; then
    echo "[错误] 缺少版本号参数"
    usage
    exit 1
fi
VERSION="${VERSION#v}"
VERSION="${VERSION#V}"

if ! printf '%s' "$VERSION" | grep -Eq '^[0-9][0-9A-Za-z._-]*$'; then
    echo "[错误] 非法的版本号：$VERSION"
    exit 1
fi

# 相对路径的更新说明文件按调用方当前目录解析
if [ -n "$NOTES_FILE" ] && [ "${NOTES_FILE#/}" = "$NOTES_FILE" ]; then
    NOTES_FILE="$ORIG_PWD/$NOTES_FILE"
fi

# ---- 1/4 版本号一致性 ----
echo
echo "[1/4] 校验版本号一致性：$VERSION ..."
VERSION_FAILED=0
check_version() {
    local rel="$1" pattern="$2"
    local file="$HUB_DIR/$rel"
    if [ ! -f "$file" ] || ! grep -qF "$pattern" "$file"; then
        echo "  [不一致] $rel  期望包含: $pattern"
        VERSION_FAILED=1
    fi
}
check_version "pom.xml" "<version>$VERSION</version>"
check_version "hub-ui/pom.xml" "<version>$VERSION</version>"
check_version "hub-agent/pom.xml" "<version>$VERSION</version>"
check_version "hub-app/pom.xml" "<version>$VERSION</version>"
check_version "hub-app/src/main/java/com/gamelist/guardian/GuardianApp.java" "VERSION = \"$VERSION\""
check_version "hub-agent/src/main/java/com/fkl/hub/agent/HubInfo.java" "VERSION = \"$VERSION\""
check_version "build-hub.bat" "set \"APP_VERSION=$VERSION\""
check_version "build-hub.sh" "APP_VERSION=\"$VERSION\""
if [ "$VERSION_FAILED" -ne 0 ]; then
    echo "[错误] 版本号不一致，请先将以上文件的版本号同步修改为 $VERSION"
    exit 1
fi
echo "[信息] 版本号校验通过（8 处）"

# ---- 2/4 打包 ----
echo
if [ "$SKIP_BUILD" -eq 1 ]; then
    echo "[2/4] 跳过打包（--skip-build）"
else
    echo "[2/4] 调用 build-hub.sh 打包 ..."
    bash "$HUB_DIR/build-hub.sh"
fi

# ---- 3/4 检查安装包与 gh ----
ARCHIVE="$FK_ROOT/distribution/fkl-hub/$APP_NAME-$VERSION-universal.tar.gz"
if [ ! -f "$ARCHIVE" ]; then
    echo "[错误] 未找到安装包：$ARCHIVE"
    echo "       请先执行 build-hub.sh，或确认 build-hub.sh 中 APP_VERSION 与 $VERSION 一致"
    exit 1
fi
if ! command -v gh >/dev/null 2>&1; then
    echo "[错误] 未找到 GitHub CLI（gh），请先安装：https://cli.github.com/"
    exit 1
fi
if ! gh auth status >/dev/null 2>&1; then
    echo "[错误] gh 尚未登录，请先执行：gh auth login"
    exit 1
fi
TAG="v$VERSION"
if gh release view "$TAG" -R "$HUB_REPO" >/dev/null 2>&1; then
    echo
    echo "[4/4] Release $TAG 已存在（$HUB_REPO），上传安装包 ..."
    gh release upload "$TAG" "$ARCHIVE" -R "$HUB_REPO"
else
    echo
    echo "[4/4] 创建 GitHub Release $TAG（$HUB_REPO）..."
    GH_ARGS=(release create "$TAG" "$ARCHIVE" -R "$HUB_REPO" --title "$APP_NAME $VERSION")
    if [ -n "$NOTES_FILE" ]; then
        if [ ! -f "$NOTES_FILE" ]; then
            echo "[错误] 未找到更新说明文件：$NOTES_FILE"
            exit 1
        fi
        GH_ARGS+=(--notes-file "$NOTES_FILE")
    else
        GH_ARGS+=(--generate-notes)
    fi
    if [ "${#EXTRA_FLAGS[@]}" -gt 0 ]; then
        GH_ARGS+=("${EXTRA_FLAGS[@]}")
    fi
    gh "${GH_ARGS[@]}"
fi

echo
echo "Release 已发布："
echo "  仓库：$HUB_REPO  标签：$TAG"
echo "  页面：https://github.com/$HUB_REPO/releases/tag/$TAG"
