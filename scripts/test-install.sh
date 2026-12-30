#!/usr/bin/env bash
set -euo pipefail
P="$(cd "$(dirname "$0")/.." && pwd)"
KOTLIN="${GRADLE_HOME:?Set GRADLE_HOME to Gradle 8.9 distribution}/lib"
JDK="${JAVA_HOME:?Set JAVA_HOME to JDK 17}"
STD="$KOTLIN/kotlin-stdlib-1.9.23.jar"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
"$JDK/bin/java" -cp "$KOTLIN/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -classpath "$STD" -d "$TMP" "$P/app/src/main/java/dev/rift/archive/ApkBundle.kt" "$P/app/src/main/java/dev/rift/archive/ApkManifest.kt" "$P/tests/install/ApkBundleTest.kt"
"$JDK/bin/java" -cp "$TMP:$STD" dev.rift.archive.ApkBundleTestKt
python3 - "$P" <<'PY'
import pathlib,sys,xml.etree.ElementTree as ET
p=pathlib.Path(sys.argv[1])/'app/src/main'
manifest=ET.parse(p/'AndroidManifest.xml').getroot()
ns='{http://schemas.android.com/apk/res/android}'
assert any(x.get(ns+'name')=='android.permission.REQUEST_INSTALL_PACKAGES' for x in manifest.findall('uses-permission'))
receiver=next(x for x in manifest.find('application').findall('receiver') if x.get(ns+'name')=='.InstallResultReceiver')
assert receiver.get(ns+'exported')=='false'
main=(p/'java/dev/rift/archive/MainActivity.kt').read_text()
activate=main.split('private fun activate(',1)[1].split('private inner class BrowserCell',1)[0]
assert activate.index('isInstallable(item.name)->installItems')<activate.index('isArchive(item.name)->archiveOpen')
assert 'canRequestPackageInstalls()' in main and 'Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES' in main
installer=(p/'java/dev/rift/archive/PackageInstalls.kt').read_text()
assert 'USER_ACTION_REQUIRED' in installer and 'USER_ACTION_NOT_REQUIRED' not in installer
assert 'session.fsync(output)' in installer and 'installer.abandonSession(id)' in installer
print('Installation routing, permission, confirmation and cleanup: 6 assertions passed')
PY
