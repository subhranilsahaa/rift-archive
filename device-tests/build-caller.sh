#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Set SDK path}}"
TOOLS="$SDK/build-tools/35.0.0"; ANDROID="$SDK/platforms/android-35/android.jar"
JDK="${JAVA_HOME:?Set JDK17}"; B="${RIFT_TEST_BUILD:-$(mktemp -d)}"
mkdir -p "$B/classes" "$B/dex"
"$TOOLS/aapt2" link -I "$ANDROID" --manifest caller/AndroidManifest.xml --min-sdk-version 26 --target-sdk-version 34 -o "$B/test.apk"
"$JDK/bin/javac" -source 17 -target 17 -cp "$ANDROID" -d "$B/classes" caller/src/dev/rift/testcaller/CallerActivity.java
"$JDK/bin/jar" cf "$B/test.jar" -C "$B/classes" .
"$TOOLS/d8" --min-api 26 --lib "$ANDROID" --output "$B/dex" "$B/test.jar"
python3 - "$B/test.apk" "$B/dex/classes.dex" <<'PY'
import zipfile,sys
with zipfile.ZipFile(sys.argv[1],"a",zipfile.ZIP_DEFLATED) as z:z.write(sys.argv[2],"classes.dex")
PY
"$TOOLS/zipalign" -f 4 "$B/test.apk" "$B/aligned.apk"
"$JDK/bin/keytool" -genkeypair -keystore "$B/key.jks" -storepass android -alias test -keypass android -dname "CN=Rift Test" -keyalg RSA -keysize 2048 -validity 3650 >/dev/null 2>&1
JAVA_HOME="$JDK" "$TOOLS/apksigner" sign --ks "$B/key.jks" --ks-pass pass:android --key-pass pass:android --out "$B/RiftPickerTest.apk" "$B/aligned.apk"
echo "$B/RiftPickerTest.apk"
