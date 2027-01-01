#!/bin/sh
# ============================================================
#  fkl-hub launcher (Linux / macOS)
#  Works with the Tomcat-style universal package layout:
#    bin/fkl-hub.sh   bin/fkl-hub.bat   app/hub-app-*.jar   fk/
#    (optional) runtime/<os>-<arch>/bin/java
#  Requires Java 17+ unless a bundled runtime is present.
#  Usage: ./bin/fkl-hub.sh [--minimized] [--bigscreen] [--fk-dir=DIR]
#                          [--home=DIR] [--check-updates] [--version]
# ============================================================
set -eu

# Resolve the package root (parent of bin/)
SELF="$0"
case "$SELF" in
    */*) ;;
    *)
        # invoked as a bare command found on PATH
        if [ ! -f "$SELF" ]; then
            FOUND="$(command -v -- "$SELF" 2>/dev/null || true)"
            if [ -n "$FOUND" ]; then
                SELF="$FOUND"
            fi
        fi
        ;;
esac
if command -v readlink >/dev/null 2>&1; then
    RESOLVED="$(readlink -f "$SELF" 2>/dev/null || true)"
    if [ -n "$RESOLVED" ]; then
        SELF="$RESOLVED"
    fi
fi
BIN_DIR="$(CDPATH= cd -- "$(dirname -- "$SELF")" && pwd)"
BASE="$(CDPATH= cd -- "$BIN_DIR/.." && pwd)"
APP_DIR="$BASE/app"

HUB_JAR=""
for j in "$APP_DIR"/hub-app-*.jar; do
    if [ -f "$j" ]; then
        HUB_JAR="$j"
    fi
done
if [ -z "$HUB_JAR" ]; then
    echo "[ERROR] Missing hub-app-*.jar under $APP_DIR" >&2
    exit 1
fi

# OS / arch tags used by runtime/<os>-<arch>
OS_NAME="$(uname -s 2>/dev/null || echo Linux)"
case "$OS_NAME" in
    Linux*)  RT_OS="linux" ;;
    Darwin*) RT_OS="mac" ;;
    *)       RT_OS="$(printf '%s' "$OS_NAME" | tr '[:upper:]' '[:lower:]')" ;;
esac
ARCH_NAME="$(uname -m 2>/dev/null || echo unknown)"
case "$ARCH_NAME" in
    x86_64|amd64)   RT_ARCH="x64" ;;
    aarch64|arm64)  RT_ARCH="arm64" ;;
    *)              RT_ARCH="$ARCH_NAME" ;;
esac

# ---- locate Java: bundled runtime > JAVA_HOME > PATH ----
JAVA=""
for cand in "$BASE/runtime/$RT_OS-$RT_ARCH/bin/java" "${JAVA_HOME:+$JAVA_HOME/bin/java}"; do
    if [ -n "$cand" ] && [ -x "$cand" ]; then
        JAVA="$cand"
        break
    fi
done
if [ -z "$JAVA" ] && command -v java >/dev/null 2>&1; then
    JAVA="$(command -v java)"
fi
if [ -z "$JAVA" ]; then
    echo "[ERROR] Java 17+ was not found." >&2
    echo "        Install a JDK/JRE 17+, set JAVA_HOME, or put a runtime in $BASE/runtime/$RT_OS-$RT_ARCH" >&2
    exit 1
fi

# ---- verify Java 17+ ----
VER_LINE="$("$JAVA" -version 2>&1 | head -n 1)"
JAVA_VER="$(printf '%s' "$VER_LINE" | sed -n 's/.*version "\([^"]*\)".*/\1/p')"
JAVA_MAJOR="${JAVA_VER%%.*}"
case "$JAVA_MAJOR" in
    ''|*[!0-9]*)
        echo "[ERROR] Failed to detect the Java version of $JAVA ($VER_LINE)" >&2
        exit 1
        ;;
esac
if [ "$JAVA_MAJOR" -eq 1 ]; then
    JAVA_MAJOR=0
fi
if [ "$JAVA_MAJOR" -lt 17 ]; then
    echo "[ERROR] Java 17+ is required, but found Java $JAVA_VER ($JAVA)" >&2
    echo "        Set JAVA_HOME to a JDK/JRE 17+ or put a runtime in $BASE/runtime/$RT_OS-$RT_ARCH" >&2
    exit 1
fi

case "${1:-}" in
    -h|--help|/?)
        cat <<EOF
Usage: $(basename "$0") [options]
  --minimized        start minimized to system tray
  --bigscreen        start directly into big-screen mode
  --fk-dir=DIR       override the FK directory
  --home=DIR         override the home directory (default: package root)
  --check-updates    check GitHub Releases for updates and exit
  --version          print version and exit
EOF
        exit 0
        ;;
esac

# Run from the package root so relative paths resolve as in the Windows launcher
cd "$BASE"
# shellcheck disable=SC2086
exec "$JAVA" ${JAVA_OPTS:-} \
    -Dfile.encoding=UTF-8 \
    -Dfkl.base="$BASE" \
    -Dguardian.home="$BASE" \
    -Dhub.home="$BASE" \
    -cp "$APP_DIR/*" \
    com.gamelist.guardian.GuardianApp --home="$BASE" "$@"
