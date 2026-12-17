#!/bin/bash
# Shiftroid build script (no Gradle; javac + Android SDK build-tools only)
#
# Environment variables:
#   JAVA_HOME        JDK 17 home (default: java/keytool from PATH)
#   ANDROID_HOME / ANDROID_SDK_ROOT
#                    Android SDK root (default: ~/Android/Sdk)
#   KEYSTORE         release keystore path (default: debug keystore,
#                    generated under build/ if missing)
#   KEYSTORE_PASS    keystore password (required when KEYSTORE is set;
#                    a generated debug keystore uses the standard debug password)
#   KEY_ALIAS        key alias (default: shiftroid, or androiddebugkey
#                    for the auto-generated debug keystore)
#   KEY_PASS         key password (default: same as KEYSTORE_PASS)
#   UNSIGNED         if set to 1, skip signing and output the zipaligned
#                    unsigned APK as shiftroid.apk (for F-Droid, which
#                    signs with its own key)
#   SHIFTROID_TOOLCHAIN
#                    optional local toolchain dir containing
#                    jdk-*/ and sdk/ (used only if the above are unset)
set -e
cd "$(dirname "$0")"

# --- JDK ---
if [ -z "$JAVA_HOME" ] && [ -n "$SHIFTROID_TOOLCHAIN" ]; then
  for d in "$SHIFTROID_TOOLCHAIN"/jdk-*/; do [ -x "${d}bin/javac" ] && JAVA_HOME="${d%/}"; done
fi
if [ -n "$JAVA_HOME" ]; then
  JAVAC="$JAVA_HOME/bin/javac"; KEYTOOL="$JAVA_HOME/bin/keytool"
  export PATH="$JAVA_HOME/bin:$PATH"  # d8/apksigner invoke java from PATH
else
  JAVAC="$(command -v javac)"; KEYTOOL="$(command -v keytool)"
fi
[ -n "$JAVAC" ] || { echo "error: javac not found (set JAVA_HOME)"; exit 1; }

# --- Android SDK ---
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ] && [ -n "$SHIFTROID_TOOLCHAIN" ] && [ -d "$SHIFTROID_TOOLCHAIN/sdk" ]; then
  SDK="$SHIFTROID_TOOLCHAIN/sdk"
fi
[ -z "$SDK" ] && SDK="$HOME/Android/Sdk"
BT="$(ls -d "$SDK"/build-tools/*/ 2>/dev/null | sort -V | tail -1)"
BT="${BT%/}"
AJAR="$(ls "$SDK"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -1)"
[ -n "$BT" ] && [ -n "$AJAR" ] || {
  echo "error: Android SDK not found under $SDK"
  echo "install: sdkmanager \"platforms;android-34\" \"build-tools;34.0.0\""
  exit 1
}

rm -rf build && mkdir -p build/classes build/dex
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/unsigned.apk -I "$AJAR" --manifest AndroidManifest.xml build/res.zip
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -classpath "$AJAR" -d build/classes \
  $(find src -name '*.java')
"$BT/d8" --min-api 21 --lib "$AJAR" --output build/dex $(find build/classes -name '*.class')
cp build/unsigned.apk build/shiftroid.apk
python3 -c "import zipfile; z=zipfile.ZipFile('build/shiftroid.apk','a'); z.write('build/dex/classes.dex','classes.dex'); z.close()"
"$BT/zipalign" -f 4 build/shiftroid.apk build/aligned.apk

# --- Signing ---
if [ "${UNSIGNED:-}" = "1" ]; then
  cp build/aligned.apk shiftroid.apk
  echo "note: unsigned APK (UNSIGNED=1); sign it externally (e.g. F-Droid)"
  "$BT/aapt2" dump badging shiftroid.apk | head -6
  ls -lh shiftroid.apk
  exit 0
fi
KS="${KEYSTORE:-}"
KS_PASS="${KEYSTORE_PASS:-}"
KEY_PASS="${KEY_PASS:-}"
if [ -z "$KS" ] && [ -n "$SHIFTROID_TOOLCHAIN" ] && [ -f "$SHIFTROID_TOOLCHAIN/shiftroid.keystore" ]; then
  KS="$SHIFTROID_TOOLCHAIN/shiftroid.keystore"
  KEY_ALIAS="${KEY_ALIAS:-shiftroid}"
fi
if [ -z "$KS" ]; then
  KS="build/debug.keystore"
  KS_PASS="${KS_PASS:-android}"
  KEY_ALIAS="${KEY_ALIAS:-androiddebugkey}"
  KEY_PASS="${KEY_PASS:-$KS_PASS}"
  if [ ! -f "$KS" ]; then
    "$KEYTOOL" -genkeypair -keystore "$KS" -storepass "$KS_PASS" -keypass "$KEY_PASS" \
      -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
      -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
    echo "note: signed with a generated debug keystore ($KS)"
  fi
fi
[ -n "$KS_PASS" ] || { echo "error: set KEYSTORE_PASS for the keystore at $KS"; exit 1; }
KEY_PASS="${KEY_PASS:-$KS_PASS}"
KEY_ALIAS="${KEY_ALIAS:-shiftroid}"
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KEY_PASS" \
  --ks-key-alias "$KEY_ALIAS" --out shiftroid.apk build/aligned.apk
"$BT/apksigner" verify shiftroid.apk
"$BT/aapt2" dump badging shiftroid.apk | head -6
ls -lh shiftroid.apk
