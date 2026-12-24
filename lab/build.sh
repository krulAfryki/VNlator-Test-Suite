#!/usr/bin/env bash
# Compiles the player of the compatibility test mode (app sources, unchanged) with the lab harness into testlab.jar.
# Usage: build.sh [out.jar]. KOTLIN_LIB: a directory with kotlin-compiler-embeddable and its libraries (Gradle's lib).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
src="$here/../../../app/src/main/java/com/winlator/cmod/testlab"
out="${1:-/tmp/testlab.jar}"
lib="${KOTLIN_LIB:-$(dirname "$(ls /opt/gradle*/lib/kotlin-compiler-embeddable-*.jar | head -1)")}"
stdlib="$(ls "$lib"/kotlin-stdlib-[0-9]*.jar | head -1)"
extra="${TESTLAB_CP:-}"
# Only the player belongs to the lab, not the app's glue around it. The text reader needs ONNX Runtime (TESTLAB_CP).
files=("$src"/{AutoPlayer,EngineSkip,HoverProbe,MovieJudge,PlayerWords,ScreenAnalysis,TestLabApi}.kt)
if [ -n "$extra" ]; then mapfile -t -O "${#files[@]}" files < <(grep -L "^import android" "$src"/Ocr*.kt); files+=("$here/reader/OcrLabReader.kt"); else files+=("$here/reader/NoReader.kt"); fi
files+=("$here"/*.kt)
JAVA_TOOL_OPTIONS= _JAVA_OPTIONS= java -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -classpath "$stdlib${extra:+:$extra}" -jvm-target 17 -d "$out" "${files[@]}" 2>&1 | grep -v '^warning:' || true
[ -s "$out" ] && echo "built $out"
