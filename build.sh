#!/usr/bin/env bash
# Reproducible build script for PowerPatcher (patcher.dex) & flashable module ZIP
set -euo pipefail

ANDROID_JAR="${ANDROID_JAR:?Set ANDROID_JAR=/path/to/android.jar (API 26+)}"
D8_JAR="${D8_JAR:?Set D8_JAR=/path/to/d8.jar}"

BUILD_DIR="$(mktemp -d)"
trap 'rm -rf "$BUILD_DIR"' EXIT

javac --release 11 -cp "$ANDROID_JAR" src/PowerPatcher.java -d "$BUILD_DIR"
java -cp "$D8_JAR" com.android.tools.r8.D8 --min-api 26 --release --lib "$ANDROID_JAR" --output "$BUILD_DIR" "$BUILD_DIR"/*.class
cp -f "$BUILD_DIR/classes.dex" patcher.dex

VERSION="$(sed -n 's/^version=//p' module.prop | head -n 1)"
ZIP_NAME="poco-f6-battery-opt-${VERSION}.zip"
rm -f "$ZIP_NAME"
zip -r9 "$ZIP_NAME" \
  META-INF module.prop customize.sh service.sh control.sh action.sh uninstall.sh patcher.dex webroot \
  -x "*.DS_Store"

echo "Built $ZIP_NAME ($(wc -c < "$ZIP_NAME") bytes)"
