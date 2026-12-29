#!/usr/bin/env bash
# Reproducible SDK-only build used for the first signed debug APK.
# Prerequisites: JDK 17, Android SDK Platform 35 + Build Tools 35.0.0,
# Gradle 8.9 distribution (for its local Kotlin compiler), Python 3, curl, unzip.
# Run scripts/build-native.sh first if native source changes.
set -euo pipefail
P="$(cd "$(dirname "$0")/.." && pwd)"
B="${RIFT_BUILD_DIR:-$P/.manual-build}"
D="$B/deps"
# Read the single source of version truth, including the Shizuku service ABI.
VERSION_CODE="$(sed -nE 's/^[[:space:]]*versionCode[[:space:]]*=[[:space:]]*([0-9]+).*$/\1/p' "$P/app/build.gradle.kts")"
VERSION_NAME="$(sed -nE 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"([^"]+)".*$/\1/p' "$P/app/build.gradle.kts")"
[[ "$VERSION_CODE" =~ ^[0-9]+$ && "$VERSION_NAME" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Invalid Gradle version"; exit 1; }
APK="$B/Rift-Archive-$VERSION_NAME.apk"
JDK="${JAVA_HOME:?Set JAVA_HOME to JDK 17}"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Set ANDROID_SDK_ROOT}}"
TOOLS="$SDK/build-tools/35.0.0"
ANDROID="$SDK/platforms/android-35/android.jar"
KOTLIN="${GRADLE_HOME:?Set GRADLE_HOME to Gradle 8.9 distribution}/lib"
STD="$KOTLIN/kotlin-stdlib-1.9.23.jar"
export PATH="$JDK/bin:$PATH"
mkdir -p "$D"
for a in api provider shared aidl; do
  if [[ ! -f "$D/$a/classes.jar" ]]; then
    artifact="dev/rikka/shizuku/$a/13.1.5/$a-13.1.5.aar"
    curl -fLsS --retry 1 --max-time 30 "https://repo1.maven.org/maven2/$artifact" -o "$D/$a.aar" || curl -fLsS --retry 2 --max-time 60 "https://maven-central.storage-download.googleapis.com/maven2/$artifact" -o "$D/$a.aar"
    mkdir -p "$D/$a"; unzip -qo "$D/$a.aar" -d "$D/$a"
  fi
done
if [[ ! -f "$D/annotation.jar" ]]; then
  curl -fLsS --retry 3 'https://dl.google.com/dl/android/maven2/androidx/annotation/annotation/1.3.0/annotation-1.3.0.jar' -o "$D/annotation.jar"
fi
rm -rf "$B/gen" "$B/classes" "$B/dex"
mkdir -p "$B/gen/dev/rift/archive" "$B/classes" "$B/dex"
[[ -f "$P/app/src/main/jniLibs/arm64-v8a/librift_core.so" ]] || { echo "Run scripts/build-native.sh first"; exit 1; }
sed 's/<manifest xmlns:android=/<manifest package="dev.rift.archive" xmlns:android=/; s/\${applicationId}/dev.rift.archive/g' "$P/app/src/main/AndroidManifest.xml" > "$B/AndroidManifest.xml"
"$TOOLS/aidl" --lang=java -p"$SDK/platforms/android-35/framework.aidl" -I"$P/app/src/main/aidl" -o"$B/gen" "$P/app/src/main/aidl/dev/rift/archive/IFileService.aidl"
cat > "$B/gen/dev/rift/archive/BuildConfig.java" <<JAVA
package dev.rift.archive;
public final class BuildConfig { public static final boolean DEBUG = true; public static final int VERSION_CODE=$VERSION_CODE; }
JAVA
"$TOOLS/aapt2" compile --dir "$P/app/src/main/res" -o "$B/res.zip"
"$TOOLS/aapt2" link -I "$ANDROID" --manifest "$B/AndroidManifest.xml" --java "$B/gen" --min-sdk-version 26 --target-sdk-version 34 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" -o "$B/base.apk" "$B/res.zip"
CLASSPATH="$ANDROID:$STD:$D/annotation.jar:$D/api/classes.jar:$D/provider/classes.jar:$D/shared/classes.jar:$D/aidl/classes.jar"
find "$B/gen" -name '*.java' -print0 | xargs -0 "$JDK/bin/javac" -source 17 -target 17 -cp "$CLASSPATH" -d "$B/classes"
"$JDK/bin/java" -Xmx2g -cp "$KOTLIN/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -classpath "$CLASSPATH:$B/classes" -d "$B/classes" "$P/app/src/main/java/dev/rift/archive/"*.kt
"$JDK/bin/jar" cf "$B/app.jar" -C "$B/classes" .
"$TOOLS/d8" --min-api 26 --lib "$ANDROID" --output "$B/dex" "$B/app.jar" "$STD" "$D/annotation.jar" "$D/api/classes.jar" "$D/provider/classes.jar" "$D/shared/classes.jar" "$D/aidl/classes.jar"
python3 - "$B/base.apk" "$B/dex" "$P/app/src/main/jniLibs" "$P/app/src/main/assets" <<'PY'
from pathlib import Path
import sys, zipfile
apk,dex,lib,assets=map(Path,sys.argv[1:])
with zipfile.ZipFile(apk,'a',compression=zipfile.ZIP_DEFLATED) as z:
 for f in dex.glob('classes*.dex'): z.write(f,f.name)
 for f in lib.rglob('*.so'): z.write(f,'lib/'+str(f.relative_to(lib)))
 for f in assets.rglob('*'):
  if f.is_file():z.write(f,'assets/'+str(f.relative_to(assets)))
PY
"$TOOLS/zipalign" -f -P 16 4 "$B/base.apk" "$B/aligned.apk"
KEY="${RIFT_DEBUG_KEYSTORE:-$P/development-signing/rift-debug.keystore}"
if [[ ! -f "$KEY" ]]; then
  mkdir -p "$(dirname "$KEY")"
  "$JDK/bin/keytool" -genkeypair -keystore "$KEY" -storepass android -alias androiddebugkey -keypass android -dname "CN=Rift Debug,O=Rift,C=IN" -keyalg RSA -keysize 2048 -validity 10000
fi
"$TOOLS/apksigner" sign --ks "$KEY" --ks-pass pass:android --key-pass pass:android --out "$APK" "$B/aligned.apk"
"$TOOLS/apksigner" verify --verbose "$APK"
printf '\nBuilt %s\n' "$APK"
