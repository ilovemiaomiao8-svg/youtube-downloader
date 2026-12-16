#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

SKIP_BUILD=0
if [[ "${1:-}" == "--skip-build" ]]; then
  SKIP_BUILD=1
fi

OS_RAW="$(uname -s)"
ARCH_RAW="$(uname -m)"

case "$OS_RAW" in
  Darwin*) PLATFORM="macos" ;;
  Linux*)  PLATFORM="linux" ;;
  *)
    echo "[ERROR] Unsupported POSIX OS: $OS_RAW" >&2
    exit 1
    ;;
esac

case "$ARCH_RAW" in
  arm64|aarch64) ARCH="arm64" ;;
  x86_64|amd64)  ARCH="x64" ;;
  *)             ARCH="$ARCH_RAW" ;;
esac

if ! command -v jlink >/dev/null 2>&1 || ! command -v jpackage >/dev/null 2>&1; then
  echo "[ERROR] JDK 21+ with jlink and jpackage is required in PATH." >&2
  exit 1
fi

APP_VERSION="$(sed -n 's:.*<version>\(.*\)</version>.*:\1:p' pom.xml | head -n 1 | tr -d '[:space:]')"
if [[ -z "$APP_VERSION" ]]; then
  echo "[ERROR] Failed to detect project version from pom.xml" >&2
  exit 1
fi

echo "========================================================================"
echo "  Building Portable Package: DownloadStudio v${APP_VERSION} (${PLATFORM}-${ARCH})"
echo "========================================================================"

if [[ "$SKIP_BUILD" == "0" ]]; then
  mvn clean package
fi

FAT_JAR="target/youtube-downloader-${APP_VERSION}.jar"
if [[ ! -f "$FAT_JAR" ]]; then
  echo "[ERROR] Fat JAR not found: $FAT_JAR" >&2
  exit 1
fi

STAGE_INPUT="target/portable-input"
STAGE_RUNTIME="target/portable-runtime"
STAGE_LAUNCHER="target/portable-cli.properties"
OUT_DIR="dist"
APP_NAME="DownloadStudio"

rm -rf "$STAGE_INPUT" "$STAGE_RUNTIME" "$OUT_DIR/${APP_NAME}" "$OUT_DIR/${APP_NAME}.app"
mkdir -p "$STAGE_INPUT" "$OUT_DIR"
cp "$FAT_JAR" "$STAGE_INPUT/"

echo "[INFO] Creating trimmed Java 21 runtime image with jlink..."
JLINK_MODULES="java.base,java.desktop,java.logging,java.management,java.naming,java.net.http,java.prefs,java.sql,java.xml,jdk.charsets,jdk.crypto.cryptoki,jdk.crypto.ec,jdk.httpserver,jdk.jfr,jdk.unsupported,jdk.zipfs"
jlink \
  --add-modules "$JLINK_MODULES" \
  --strip-debug \
  --no-header-files \
  --no-man-pages \
  --compress=zip-6 \
  --output "$STAGE_RUNTIME"

cat > "$STAGE_LAUNCHER" <<'EOF'
description=Download Studio CLI
EOF

echo "[INFO] Assembling portable app-image with jpackage..."
jpackage \
  --type app-image \
  --name "$APP_NAME" \
  --app-version "$APP_VERSION" \
  --vendor "Download Studio" \
  --description "All-in-One Video, HTTP, BitTorrent & Synology NAS Downloader" \
  --input "$STAGE_INPUT" \
  --main-jar "youtube-downloader-${APP_VERSION}.jar" \
  --main-class "com.ytdl.Main" \
  --runtime-image "$STAGE_RUNTIME" \
  --java-options "-Dfile.encoding=UTF-8" \
  --java-options "-Djava.net.useSystemProxies=true" \
  --add-launcher "ytdl-cli=${STAGE_LAUNCHER}" \
  --dest "$OUT_DIR"

if [[ "$PLATFORM" == "macos" ]]; then
  ARCHIVE_NAME="${APP_NAME}-${APP_VERSION}-macos-${ARCH}-portable.zip"
  ARCHIVE_PATH="${OUT_DIR}/${ARCHIVE_NAME}"
  rm -f "$ARCHIVE_PATH" "${ARCHIVE_PATH}.sha256"
  echo "[INFO] Compressing macOS bundle ${ARCHIVE_PATH} ..."
  ditto -c -k --sequesterRsrc --keepParent "${OUT_DIR}/${APP_NAME}.app" "$ARCHIVE_PATH"
  shasum -a 256 "$ARCHIVE_PATH" | awk -v name="$ARCHIVE_NAME" '{print tolower($1) "  " name}' > "${ARCHIVE_PATH}.sha256"
else
  ARCHIVE_NAME="${APP_NAME}-${APP_VERSION}-linux-${ARCH}-portable.tar.gz"
  ARCHIVE_PATH="${OUT_DIR}/${ARCHIVE_NAME}"
  rm -f "$ARCHIVE_PATH" "${ARCHIVE_PATH}.sha256"
  echo "[INFO] Compressing Linux portable tarball ${ARCHIVE_PATH} ..."
  tar -C "$OUT_DIR" -czf "$ARCHIVE_PATH" "$APP_NAME"
  sha256sum "$ARCHIVE_PATH" | awk -v name="$ARCHIVE_NAME" '{print tolower($1) "  " name}' > "${ARCHIVE_PATH}.sha256"
fi

echo ""
echo "[OK] Portable build ready!"
echo "     Archive  : ${ARCHIVE_PATH}"
echo "     Checksum : ${ARCHIVE_PATH}.sha256"
