#!/bin/sh
# Builds dist/TermLink-Android.apk with only the Android platform SDK (no Gradle, no Kotlin, no libraries).
# Needs: a JDK (8-21), and the Android SDK pieces aapt, dx (or d8), zipalign, apksigner and a platform android.jar
# (API 23 or newer). On Debian/Ubuntu:
#   sudo apt install android-sdk-platform-23 aapt dalvik-exchange zipalign apksigner
# Environment overrides: ANDROID_JAR, AAPT, DX, ZIPALIGN, APKSIGNER, KEYSTORE.
set -e
cd "$(dirname "$0")/.."
ROOT=$(cd .. && pwd)
ANDROID_JAR=${ANDROID_JAR:-$(ls /usr/lib/android-sdk/platforms/*/android.jar 2>/dev/null | tail -1)}
AAPT=${AAPT:-aapt}
DX=${DX:-dalvik-exchange}
ZIPALIGN=${ZIPALIGN:-zipalign}
APKSIGNER=${APKSIGNER:-apksigner}
KEYSTORE=${KEYSTORE:-$HOME/.termlink-debug.keystore}
[ -f "$ANDROID_JAR" ] || { echo "android.jar not found; set ANDROID_JAR"; exit 1; }
B=build
rm -rf "$B"; mkdir -p "$B/classes" "$B/dex"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
echo "== compile (Java 8 bytecode against $ANDROID_JAR)"
javac -source 8 -target 8 -bootclasspath "$ANDROID_JAR" -Xlint:-options -encoding UTF-8 \
      -d "$B/classes" $(find src -name '*.java')
echo "== dex"
"$DX" --dex --min-sdk-version=23 --output="$B/dex/classes.dex" "$B/classes"
echo "== package"
"$AAPT" package -f -M AndroidManifest.xml -S res -I "$ANDROID_JAR" -F "$B/unsigned.apk"
( cd "$B/dex" && "$AAPT" add ../unsigned.apk classes.dex >/dev/null )
"$ZIPALIGN" -f 4 "$B/unsigned.apk" "$B/aligned.apk"
if [ ! -f "$KEYSTORE" ]; then
  echo "== creating signing key $KEYSTORE (keep it: updates must be signed with the same key)"
  keytool -genkeypair -keystore "$KEYSTORE" -storepass termlink -keypass termlink -alias termlink \
          -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=TermLink self-built" >/dev/null 2>&1
fi
mkdir -p "$ROOT/dist"
"$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass pass:termlink --key-pass pass:termlink --ks-key-alias termlink \
          --min-sdk-version 23 --out "$ROOT/dist/TermLink-Android.apk" "$B/aligned.apk"
"$APKSIGNER" verify --min-sdk-version 23 "$ROOT/dist/TermLink-Android.apk"
echo "built dist/TermLink-Android.apk"
