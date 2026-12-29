#!/usr/bin/env bash
set -euo pipefail
P="$(cd "$(dirname "$0")/.." && pwd)"
KOTLIN="${GRADLE_HOME:?Set GRADLE_HOME to Gradle 8.9 distribution}/lib"
JDK="${JAVA_HOME:?Set JAVA_HOME to JDK 17}"
STD="$KOTLIN/kotlin-stdlib-1.9.23.jar"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
"$JDK/bin/java" -cp "$KOTLIN/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -classpath "$STD" -d "$TMP" "$P/app/src/main/java/dev/rift/archive/SafDocumentId.kt" "$P/tests/saf/SafDocumentIdTest.kt"
"$JDK/bin/java" -cp "$TMP:$STD" dev.rift.archive.SafDocumentIdTestKt
python3 - "$P" <<'PY'
from pathlib import Path
import sys,xml.etree.ElementTree as ET
root=Path(sys.argv[1])
ns='{http://schemas.android.com/apk/res/android}'
manifest=ET.parse(root/'app/src/main/AndroidManifest.xml').getroot()
app=manifest.find('application')
p=next(p for p in app.findall('provider') if p.get(ns+'name')=='.RiftDocumentsProvider')
assert p.get(ns+'authorities')=='${applicationId}.documents'
assert p.get(ns+'permission')=='android.permission.MANAGE_DOCUMENTS'
assert p.get(ns+'exported')=='true' and p.get(ns+'grantUriPermissions')=='true'
assert p.find('intent-filter/action').get(ns+'name')=='android.content.action.DOCUMENTS_PROVIDER'
p=next(p for p in app.findall('provider') if p.get(ns+'name')=='.HandoffProvider')
assert p.get(ns+'exported')=='false'
a=next(a for a in app.findall('activity') if a.get(ns+'name')=='.PickerActivity')
assert a.find('intent-filter/action').get(ns+'name')=='android.intent.action.GET_CONTENT'
provider=(root/'app/src/main/java/dev/rift/archive/RiftDocumentsProvider.kt').read_text()
assert 'if(mode!="r")' in provider
assert 'NativeCore.openReadFd' in provider
assert 'Document.COLUMN_FLAGS->0' in provider
assert 'shizuku.execute' not in provider
print('SAF manifest, picker compatibility and read-only guards: 10 assertions passed')
PY
