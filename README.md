# VNlator test suite

The automatic compatibility test for [VNlator](https://github.com/krulAfryki/VNlator-Ludashi): it starts visual novels
one after another, plays them without a person, checks their movies and collects the logs.

The app does not contain it. It downloads the package from this repository's release `suite-latest`, checks its SHA-256
and loads it. Results go to the [compatibility list](https://github.com/krulAfryki/VNlator-Compatibility-list).

## Build
Needs JDK 17 and an Android SDK (platform 35).

```sh
lab/fetch-ocr.sh models                                   # text reader models (about 30 MB, SHA-256 pinned)
lab/fetch-ocr-jvm.sh                                      # optional: ONNX Runtime for the host test
./gradlew :suite:testDebugUnitTest :suite:assembleRelease
./check-package.sh                                        # only the suite's and ONNX Runtime's classes
./package.sh                                              # out/vn-test-suite.zip and its manifest
```

GitHub Actions does the same on every push to `main` and publishes the release. `VN_SHOTS=<dir>` makes the screen test
write pictures of the screens.

## The package
| Path | What |
|---|---|
| `suite.jar` | `classes*.dex` of the suite and ONNX Runtime |
| `lib/arm64-v8a/*.so` | ONNX Runtime |
| `models/det.onnx`, `models/rec.onnx` | text reader |
| `licences/` | GPL-3.0, ONNX Runtime (MIT), models (Apache 2.0) |

The manifest `vn-test-suite-manifest.json` has `schema`, `api`, `run`, `commit`, `size`, `sha256` (of the zip) and
`files` (path to SHA-256). The app loads `suite.jar` with a `DexClassLoader` whose parent is its own class loader and
whose library path is `lib/arm64-v8a`, and creates `com.vnlator.suite.Suite`.

## Licence
GPL-3.0, like the main repository.
