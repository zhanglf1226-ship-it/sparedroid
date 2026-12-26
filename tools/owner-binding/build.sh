#!/usr/bin/env bash
set -euo pipefail
out=$(realpath -m "${1:?absolute output folder}")
cd "$(dirname "$0")"
mkdir -p "$out"
d=$(mktemp -d)
trap 'rm -rf "$d"' EXIT
javac --release 8 -cp "$ANDROID_JAR" -d "$d/classes" LocalOwner.java Binding.java
javac --release 8 -cp "$d/classes" -d "$d/tests" BindingTest.java
java -ea -cp "$d/classes:$d/tests" io.github.tonieeie.sparedroid.ownercheck.BindingTest
java -cp "$R8_JAR" com.android.tools.r8.D8 --min-api 26 --lib "$ANDROID_JAR" --output "$d" "$d"/classes/io/github/tonieeie/sparedroid/ownercheck/*.class
aapt package -f -M AndroidManifest.xml -I "$ANDROID_JAR" -F "$d/app.apk"
(cd "$d" && aapt add app.apk classes.dex)
zipalign -f 4 "$d/app.apk" "$out/unsigned.apk"
