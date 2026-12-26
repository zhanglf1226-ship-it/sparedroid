#!/usr/bin/env bash
set -euo pipefail
out=$(realpath -m "${1:?output apk}")
cd "$(dirname "$0")"
d=$(mktemp -d)
trap 'rm -rf "$d"' EXIT
src=../../android/app/src/main/java/io/github/tonieeie/sparedroid
lib=$(echo ~/.gradle/wrapper/dists/gradle-8.9-bin/*/gradle-8.9/lib)
std=$(echo "$lib"/kotlin-stdlib-*.jar)
java -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -jvm-target 17 -no-stdlib -no-reflect -cp "$std:$ANDROID_JAR" -d "$d/probe.jar" "$src"/Owner{Activity,Identity,Record,Capture,Walk,Notice,Replay,Launch,Flow,Events,Lane}.kt "$src"/WalkDriver.kt "$src"/TrialReceipt.kt Offline.kt NoticeProbe.kt
java -cp "$R8_JAR" com.android.tools.r8.D8 --min-api 31 --lib "$ANDROID_JAR" --output "$d" "$d/probe.jar" "$std"
aapt package -f -M AndroidManifest.xml -S res -I "$ANDROID_JAR" -F "$d/app.apk"
(cd "$d" && aapt add app.apk classes.dex)
zipalign -f 4 "$d/app.apk" "$d/unsigned.apk"
export QA_PASS=$(openssl rand -hex 24)
keytool -genkeypair -storepass:env QA_PASS -keystore "$d/qa.p12" -alias offline -dname "CN=Offline Profile QA" -keyalg RSA -keysize 3072 -validity 365
apksigner sign --ks "$d/qa.p12" --ks-pass env:QA_PASS --out "$out" "$d/unsigned.apk"
apksigner verify "$out"
aapt dump permissions "$out"
sha256sum "$out"
