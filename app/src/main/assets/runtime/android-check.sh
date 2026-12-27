#!/bin/bash
set -eu
SDK=${ANDROID_HOME:-/opt/android-sdk}
DATA=${ANDCODE_DATA:-/andcode}
AAPT2=${ANDCODE_AAPT2:-/opt/andcode/bin/aapt2}
QEMU=${ANDCODE_QEMU:-/usr/bin/qemu-x86_64-static}
QEMU_PREFIX=${ANDCODE_QEMU_PREFIX:-/usr/x86_64-linux-gnu}
mkdir -p "$DATA/selftest"
"$AAPT2" version
WORK="$(mktemp -d "$DATA/selftest/android.XXXXXX")"
trap 'rm -rf -- "$WORK"' EXIT
mkdir -p "$WORK/res/values" "$WORK/classes" "$WORK/dex" "$WORK/generated"
printf '<resources><string name="app_name">AndCode environment check</string></resources>\n' > "$WORK/res/values/strings.xml"
printf '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.andcode.environmentcheck"><uses-sdk android:minSdkVersion="26" android:targetSdkVersion="35"/><application android:label="@string/app_name" android:hasCode="true"/></manifest>\n' > "$WORK/AndroidManifest.xml"
printf 'package dev.andcode.environmentcheck; public final class Check { public static int answer() { return 42; } }\n' > "$WORK/Check.java"
"$AAPT2" compile --dir "$WORK/res" -o "$WORK/resources.zip"
"$AAPT2" link -I "$SDK/platforms/android-35/android.jar" --manifest "$WORK/AndroidManifest.xml" --java "$WORK/generated" -o "$WORK/unsigned.apk" "$WORK/resources.zip"
javac -source 8 -target 8 -classpath "$SDK/platforms/android-35/android.jar" -d "$WORK/classes" "$WORK/Check.java" "$WORK/generated/dev/andcode/environmentcheck/R.java"
"$SDK/build-tools/36.1.0/d8" --lib "$SDK/platforms/android-35/android.jar" --output "$WORK/dex" $(find "$WORK/classes" -name '*.class')
python3 - "$WORK/unsigned.apk" "$WORK/dex/classes.dex" <<'PYZIP'
import sys,zipfile
with zipfile.ZipFile(sys.argv[1],'a',zipfile.ZIP_DEFLATED) as archive:
 archive.write(sys.argv[2],'classes.dex')
PYZIP
"$QEMU" -L "$QEMU_PREFIX" "$SDK/build-tools/36.1.0/zipalign" -f -P 16 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"
if [ ! -f "$DATA"/selftest/debug.jks ]; then
 keytool -genkeypair -keystore "$DATA"/selftest/debug.jks -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 3650 -dname 'CN=AndCode Environment Check'
fi
"$SDK/build-tools/36.1.0/apksigner" sign --ks "$DATA"/selftest/debug.jks --ks-pass pass:android --out "$DATA"/selftest/AndCode-environment-check.apk "$WORK/aligned.apk"
"$SDK/build-tools/36.1.0/apksigner" verify --verbose "$DATA"/selftest/AndCode-environment-check.apk
printf 'ANDCODE_ANDROID_READY\n'
