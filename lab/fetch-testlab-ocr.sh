#!/usr/bin/env bash
# Puts the text recognition models of the compatibility test mode into <assets dir>/testlab/ocr/ as det.onnx and
# rec.onnx (testlab/OcrReader). They are PaddleOCR's PP-OCRv5 mobile detector and PP-OCRv6 small recognizer (Chinese,
# English, Japanese, Latin languages) in the ONNX form published by RapidAI; licence Apache 2.0, shipped next to them. The character list is
# inside the recognizer. Files are SHA-256 pinned; any failure fails the script (no APK without them).
# Safe to run again: files that are already right are kept, so a cached directory needs no download.
# Usage: fetch-testlab-ocr.sh <assets dir>
set -euo pipefail

die() { echo "fetch-testlab-ocr: $*" >&2; exit 1; }

[ $# = 1 ] || die "usage: fetch-testlab-ocr.sh <assets dir>"
mkdir -p "$1/testlab/ocr"
dir="$(cd "$1/testlab/ocr" && pwd)"

# fetch <file> <sha256> <url>...: keeps a good file, else the first URL that gives the pinned one.
fetch() {
    local out="$1" sum="$2" url
    shift 2
    echo "$sum  $out" | sha256sum -c --status 2>/dev/null && return 0
    for url in "$@"; do
        if curl -fsSL --retry 4 --retry-delay 10 --retry-all-errors --connect-timeout 30 --max-time 600 -o "$out.part" "$url" &&
            echo "$sum  $out.part" | sha256sum -c --status; then
            mv "$out.part" "$out"
            return 0
        fi
        echo "fetch-testlab-ocr: no good file from $url" >&2
    done
    rm -f "$out.part"
    die "could not download $(basename "$out")"
}

base=https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx
fetch "$dir/det.onnx" 4d97c44a20d30a81aad087d6a396b08f786c4635742afc391f6621f5c6ae78ae "$base/PP-OCRv5/det/ch_PP-OCRv5_det_mobile.onnx"
fetch "$dir/rec.onnx" 6f327246b50388f3c176ae304bd95767ea6dc0c9ae92153ef8cbe210b3c14884 "$base/PP-OCRv6/rec/PP-OCRv6_rec_small.onnx"
fetch "$dir/LICENSE-Apache-2.0.txt" cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30 \
    https://www.apache.org/licenses/LICENSE-2.0.txt
cat > "$dir/NOTICE.txt" <<'TXT'
det.onnx: PP-OCRv5 mobile text detection model. rec.onnx: PP-OCRv6 small text recognition model.
Copyright (c) PaddlePaddle Authors (https://github.com/PaddlePaddle/PaddleOCR), Apache License 2.0.
ONNX conversion: RapidOCR (https://github.com/RapidAI/RapidOCR), Apache License 2.0.
TXT
ls -l "$dir"
