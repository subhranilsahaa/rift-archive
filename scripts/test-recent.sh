#!/usr/bin/env bash
set -euo pipefail
P="$(cd "$(dirname "$0")/.." && pwd)"
KOTLIN="${GRADLE_HOME:?Set GRADLE_HOME to Gradle 8.9 distribution}/lib"
JDK="${JAVA_HOME:?Set JAVA_HOME to JDK 17}"
STD="$KOTLIN/kotlin-stdlib-1.9.23.jar"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
"$JDK/bin/java" -cp "$KOTLIN/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -classpath "$STD" -d "$TMP" "$P/app/src/main/java/dev/rift/archive/RecentListing.kt" "$P/tests/recent/RecentListingTest.kt"
"$JDK/bin/java" -cp "$TMP:$STD" dev.rift.archive.RecentListingTestKt
# Only the normal single-item actions call may explicitly opt in.
python3 - "$P" <<'PY'
import pathlib,sys
p=pathlib.Path(sys.argv[1])/"app/src/main/java/dev/rift/archive"
main=(p/"MainActivity.kt").read_text()
gestures=(p/"RiftGestures.kt").read_text()
assert "swipeDismiss:Boolean=false" in main
assert main.count("swipeDismiss=true")==1
assert "swipeDismiss=true" in main.split("private fun itemMenu(",1)[1].split("private fun selectionMenu(",1)[0]
assert "if(!swipeDismiss)return super.dispatchTouchEvent(e)" in gestures
assert "if(view.hasWindowFocus()&&consumes())onBack()" in gestures
print("Dismissal scope and stale-back guards: 5 assertions passed")
PY
