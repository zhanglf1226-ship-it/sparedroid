#!/usr/bin/env bash
set -euo pipefail
out=$(realpath -m "${1:?output apk}")
cd "$(dirname "$0")"
d=$(mktemp -d)
trap 'rm -rf "$d"' EXIT
src=../../android/app/src/main/java/io/github/tonieeie/sparedroid
lib=$(echo ~/.gradle/wrapper/dists/gradle-8.9-bin/*/gradle-8.9/lib)
std=$(echo "$lib"/kotlin-stdlib-*.jar)
# Use the actual listener through the owner routing branch, omitting all legacy
# notification parsing and queueing even while the trial is idle.
grep -Fq 'if (OwnerEvents.consume(sbn)) return' "$src/AppNotificationListener.kt"
sed '/^    private fun handle(/,$d' "$src/AppNotificationListener.kt" |
    sed '/^            handle(sbn)$/d' > "$d/AppNotificationListener.kt"
echo '}' >> "$d/AppNotificationListener.kt"
sources=()
for source in "$src"/*.kt; do
    case "$(basename "$source")" in
        App.kt|AppNotificationListener.kt|KeepAliveService.kt|Uploader.kt) continue ;;
    esac
    sources+=("$source")
done
java -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -jvm-target 17 -no-stdlib -no-reflect -cp "$std:$ANDROID_JAR" -d "$d/probe.jar" "${sources[@]}" LocalOnly.kt Once.kt FixedInput.kt "$d/AppNotificationListener.kt"
# The notification service clears the notice gate on connection. Check the actual compiled startup.
javap -classpath "$d/probe.jar" -c io.github.tonieeie.sparedroid.LocalOnly | grep -F "PrivateShare.initialize:" >/dev/null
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
