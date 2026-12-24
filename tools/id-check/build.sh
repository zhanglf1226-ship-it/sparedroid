#!/usr/bin/env bash
# Offline diagnostic build. Does not install anything or invoke adb.
set -euo pipefail
: "${ANDROID_JAR:?path to android.jar}"
: "${ORT_JAR:?path to ONNX Runtime Android classes.jar}"
: "${R8_JAR:?path to r8.jar}"
out=$(realpath -m "${1:?output scan.jar path}")
cd "$(dirname "$0")"
d=$(mktemp -d)
trap 'rm -rf "$d"' EXIT
javac -d "$d" --release 8 -cp "$ANDROID_JAR:$ORT_JAR" Scan.java DiagnosticGate.java Glyphs.java PhoneFont.java LineMatch.java ContactLookup.java
javac -d "$d/tests" --release 8 -cp "$d" DiagnosticGateTest.java GlyphsTest.java
java -ea -cp "$d:$d/tests" DiagnosticGateTest
java -ea -Djava.awt.headless=true -cp "$d:$d/tests" GlyphsTest
java -cp "$R8_JAR" com.android.tools.r8.D8 --min-api 28 --lib "$ANDROID_JAR" \
  --output "$out" "$ORT_JAR" "$d"/*.class
