#!/usr/bin/env bash
# Packs a built suite into what the app downloads:
#   out/vn-test-suite.zip             suite.jar (the dex files), lib/arm64-v8a/*.so, models/, licences/
#   out/vn-test-suite-manifest.json   api version, run number, commit, size and SHA-256 of the zip and of every file
# Build first: lab/fetch-ocr.sh models && ./gradlew :suite:assembleRelease
# The same input gives the same bytes (fixed times, sorted names). RUN and COMMIT name the build (default 0, HEAD).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
apk="${1:-$here/suite/build/outputs/apk/release/suite-release-unsigned.apk}"
[ -f "$apk" ] || { echo "package: no $apk" >&2; exit 1; }
for f in det.onnx rec.onnx NOTICE.txt LICENSE-Apache-2.0.txt; do
    [ -f "$here/models/$f" ] || { echo "package: no models/$f (lab/fetch-ocr.sh models)" >&2; exit 1; }
done
run="${RUN:-0}"
commit="${COMMIT:-$(git -C "$here" rev-parse HEAD)}"
api="$(sed -n 's/.*const val VERSION = \([0-9][0-9]*\).*/\1/p' "$here/api/src/main/kotlin/com/winlator/cmod/suite/SuiteApi.kt")"
[ -n "$api" ] || { echo "package: no VERSION in SuiteApi.kt" >&2; exit 1; }
mkdir -p "$here/out"
python3 - "$here" "$apk" "$run" "$commit" "$api" <<'PY'
import hashlib, io, json, pathlib, re, sys, zipfile

here, apk, run, commit, api = pathlib.Path(sys.argv[1]), sys.argv[2], int(sys.argv[3]), sys.argv[4], int(sys.argv[5])

def pack(files, level=9):
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w") as z:
        for name in sorted(files):
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            info.create_system = 3
            z.writestr(info, files[name], compresslevel=level)
    return out.getvalue()

with zipfile.ZipFile(apk) as z:
    dex = {n: z.read(n) for n in z.namelist() if re.fullmatch(r"classes\d*\.dex", n)}
    files = {n: z.read(n) for n in z.namelist() if re.fullmatch(r"lib/arm64-v8a/[^/]+\.so", n)}
if not dex or not files:
    sys.exit("package: the APK has no dex files or no native libraries")
files["suite.jar"] = pack(dex)
for path in (here / "models").iterdir():
    if path.name in ("det.onnx", "rec.onnx"):
        files["models/" + path.name] = path.read_bytes()
    elif path.name in ("NOTICE.txt", "LICENSE-Apache-2.0.txt"):
        files["licences/models-" + path.name] = path.read_bytes()
files["licences/LICENSE"] = (here / "LICENSE").read_bytes()
for path in (here / "licences").iterdir():
    files["licences/" + path.name] = path.read_bytes()

data = pack(files)
digest = lambda b: hashlib.sha256(b).hexdigest()
manifest = {"schema": 1, "api": api, "run": run, "commit": commit, "size": len(data), "sha256": digest(data),
            "files": {name: digest(files[name]) for name in sorted(files)}}
(here / "out/vn-test-suite.zip").write_bytes(data)
(here / "out/vn-test-suite-manifest.json").write_text(json.dumps(manifest, indent=1) + "\n")
print(f"out/vn-test-suite.zip: {len(data)} bytes, api {api}, run {run}, {len(files)} files")
PY
