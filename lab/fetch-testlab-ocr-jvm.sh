#!/usr/bin/env bash
# The JVM build of ONNX Runtime (same version as onnxruntime-android in app/build.gradle) for OcrReaderTest and the
# lab. Deliberately not a Maven dependency: when it cannot be had, only that one test is skipped.
# Usage: fetch-testlab-ocr-jvm.sh [out.jar]   (default: app/testlab-jvm/onnxruntime.jar, read by app/build.gradle)
set -euo pipefail

out="${1:-$(dirname "$0")/../../app/testlab-jvm/onnxruntime.jar}"
sum=c46608681692b3693914defb42fa3119ad7cb6146870581ece247e0ed5793fe8
path=com/microsoft/onnxruntime/onnxruntime/1.20.0/onnxruntime-1.20.0.jar
mkdir -p "$(dirname "$out")"
echo "$sum  $out" | sha256sum -c --status 2>/dev/null && exit 0
for base in https://repo1.maven.org/maven2 https://maven-central.storage-download.googleapis.com/maven2 \
    https://repo.maven.apache.org/maven2; do
    if curl -fsSL --retry 2 --retry-delay 5 --connect-timeout 30 --max-time 600 -o "$out.part" "$base/$path" &&
        echo "$sum  $out.part" | sha256sum -c --status; then
        mv "$out.part" "$out"
        exit 0
    fi
    echo "fetch-testlab-ocr-jvm: no good file from $base" >&2
done
rm -f "$out.part"
echo "fetch-testlab-ocr-jvm: could not download onnxruntime-1.20.0.jar" >&2
exit 1
