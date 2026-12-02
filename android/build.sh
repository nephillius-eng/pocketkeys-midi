#!/usr/bin/env bash
# Builds PocketKeys.apk with plain Android SDK tools (no Gradle / Android Studio needed).
# Needs: JDK 17+, Android SDK with platforms;android-34 and build-tools;34.0.0
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/homebrew/share/android-commandlinetools}}"
BT="$SDK/build-tools/34.0.0"
JAR="$SDK/platforms/android-34/android.jar"
if [ -z "${JAVA_HOME:-}" ] && [ -d /opt/homebrew/opt/openjdk@17 ]; then export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home; fi
export PATH="${JAVA_HOME:+$JAVA_HOME/bin:}$PATH"
VERSION_CODE="${VERSION_CODE:-1}"; VERSION_NAME="${VERSION_NAME:-1.0}"

rm -rf build && mkdir -p build/gen build/classes build/dex
cp ../index.html assets/index.html
rm -rf assets/sounds assets/fonts && cp -R ../sounds assets/sounds && cp -R ../fonts assets/fonts

echo "• resources"
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/unsigned.apk -I "$JAR" --manifest AndroidManifest.xml -A assets \
  --java build/gen build/res.zip --min-sdk-version 23 --target-sdk-version 34 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME"

echo "• java"
javac --release 8 -Xlint:-options -encoding UTF-8 -classpath "$JAR" \
  -d build/classes $(find src build/gen -name '*.java')

echo "• dex"
"$BT/d8" --release --min-api 23 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
(cd build/dex && zip -q -u ../unsigned.apk classes.dex)

echo "• align + sign"
mkdir -p keystore
KS=keystore/pocketkeys.jks
# signing password: env PK_KS_PASS, or android/keystore/password.txt (git-ignored, never commit it)
KS_PASS="${PK_KS_PASS:-$(cat keystore/password.txt 2>/dev/null)}"
[ -n "$KS_PASS" ] || { echo "Set PK_KS_PASS or create android/keystore/password.txt"; exit 1; }
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -alias pocketkeys -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" -dname "CN=PocketKeys" >/dev/null 2>&1
fi
"$BT/zipalign" -p -f 4 build/unsigned.apk build/aligned.apk
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" --out ../PocketKeys.apk build/aligned.apk
"$BT/apksigner" verify ../PocketKeys.apk
echo "✓ built $(cd .. && pwd)/PocketKeys.apk ($(du -h ../PocketKeys.apk | cut -f1))"
