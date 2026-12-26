#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
d=$(mktemp -d)
trap 'rm -rf "$d"' EXIT
cp -r ../../android/{gradle,gradlew,gradle.properties,settings.gradle.kts,build.gradle.kts} "$d/"
mkdir -p "$d/app/src/"{main,test}/java
cp main/*.kt "$d/app/src/main/java/"
cp test/*.kt "$d/app/src/test/java/"
cp AndroidManifest.xml "$d/app/src/main/"
sed -e 's/io.github.tonieeie.sparedroid/io.github.tonieeie.sparedroid.routeprobe/g' -e 's/minSdk = 26/minSdk = 31/' ../../android/app/build.gradle.kts > "$d/app/build.gradle.kts"
(cd "$d" && ./gradlew --offline --max-workers=3 :app:assembleDebug :app:testDebugUnitTest)
grep '<testsuite ' "$d"/app/build/test-results/testDebugUnitTest/*.xml
cp "$d/app/build/outputs/apk/debug/app-debug.apk" "${1:?output APK path}"
