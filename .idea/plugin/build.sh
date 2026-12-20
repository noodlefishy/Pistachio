#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
IDEA_APP="${IDEA_APP:-/Applications/IntelliJ IDEA.app}"
JAVA_HOME="$IDEA_APP/Contents/jbr/Contents/Home"
KOTLINC="$IDEA_APP/Contents/plugins/Kotlin/kotlinc/bin/kotlinc"
export JAVA_HOME

OUT_DIR="$SCRIPT_DIR/build"
CLASSES_DIR="$OUT_DIR/classes"
PLUGIN_DIR="$OUT_DIR/ink-assembly"
JAR_FILE="$PLUGIN_DIR/lib/ink-assembly.jar"
ZIP_FILE="$OUT_DIR/ink-assembly-intellij.zip"

rm -rf "$OUT_DIR"
mkdir -p "$CLASSES_DIR" "$PLUGIN_DIR/lib"

# Build classpath from IntelliJ Platform jars
CP=""
for jar in "$IDEA_APP/Contents/lib"/*.jar; do
  if [ -z "$CP" ]; then
    CP="$jar"
  else
    CP="$CP:$jar"
  fi
done

echo "Compiling Kotlin sources with bundled kotlinc..."
"$KOTLINC" \
  -cp "$CP" \
  -jvm-target 21 \
  -d "$CLASSES_DIR" \
  "$SCRIPT_DIR/src/main/kotlin/dev/pistachio/ink/"*.kt

echo "Copying resources..."
cp -R "$SCRIPT_DIR/src/main/resources/"* "$CLASSES_DIR/"

echo "Packaging plugin JAR and ZIP..."
(cd "$CLASSES_DIR" && zip -qr "$JAR_FILE" .)
(cd "$OUT_DIR" && zip -qr "$ZIP_FILE" ink-assembly)

echo "Built: $ZIP_FILE"
