#!/bin/bash
set -euo pipefail
out=$(realpath -m "${1:?output file}")
cd "$(dirname "$0")"
d=$(mktemp -d)
trap 'find "$d" -type f -delete; rmdir "$d"' EXIT
javac --release 8 -cp "$ANDROID_JAR" -d "$d" NativeRoute.java HeaderGate.java ProfileGate.java ProfileCheck.java
java -cp "$R8_JAR" com.android.tools.r8.D8 --min-api 31 --lib "$ANDROID_JAR" --output "$out" "$d"/*.class
