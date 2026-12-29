#!/usr/bin/env bash
set -euo pipefail
P="$(cd "$(dirname "$0")/.." && pwd)"
KOTLIN="${GRADLE_HOME:?Set GRADLE_HOME to Gradle 8.9 distribution}/lib"
JDK="${JAVA_HOME:?Set JAVA_HOME to JDK 17}"
STD="$KOTLIN/kotlin-stdlib-1.9.23.jar"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
"$JDK/bin/java" -cp "$KOTLIN/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -classpath "$STD" -d "$TMP" "$P/app/src/main/java/dev/rift/archive/MotionPolicy.kt" "$P/app/src/main/java/dev/rift/archive/SheetDragPolicy.kt" "$P/tests/motion/MotionPolicyTest.kt"
"$JDK/bin/java" -cp "$TMP:$STD" dev.rift.archive.MotionPolicyTestKt
