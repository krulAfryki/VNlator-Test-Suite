#!/usr/bin/env bash
# Fails when the package holds a class that is not the suite's or ONNX Runtime's: a second copy of the app's Kotlin,
# AndroidX or the contract would not be the one the app uses. Usage: check-package.sh [apk]; needs dexdump (build tools).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
apk="${1:-$here/suite/build/outputs/apk/release/suite-release-unsigned.apk}"
dexdump="${DEXDUMP:-$(ls "${ANDROID_HOME:?}"/build-tools/*/dexdump | sort -V | tail -1)}"
classes="$("$dexdump" "$apk" | sed -n "s/^  Class descriptor  : 'L\(.*\);'$/\1/p")"
[ -n "$classes" ] || { echo "check-package: no classes found" >&2; exit 1; }
bad="$(printf '%s\n' "$classes" | grep -vE '^(com/vnlator/suite/|ai/onnxruntime/)' || true)"
if [ -n "$bad" ]; then
    echo "check-package: classes that must not be packaged:" >&2
    printf '%s\n' "$bad" | head -30 >&2
    exit 1
fi
printf '%s\n' "$classes" | grep -q '^com/vnlator/suite/Suite$' || { echo "check-package: no entry class" >&2; exit 1; }
echo "check-package: $(printf '%s\n' "$classes" | wc -l) classes, all the suite's or ONNX Runtime's"
