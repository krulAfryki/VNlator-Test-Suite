# Text reader (OCR) of the compatibility test mode

## Result
- `testlab/OcrReader` (PP-OCR on ONNX Runtime 1.20.0, plain Kotlin, no OpenCV). App: `OcrReader.create(context): TextReader?`;
  lab/tests: `OcrReader(File(dir))` with `det.onnx` and `rec.onnx`. Lazy load, 2 threads, no spinning, `close()` frees it,
  missing models or library: empty list and one log line. `OcrReader.normalize(text)` on both sides of a word match.
- Models: PP-OCRv5 mobile detector + PP-OCRv6 small recognizer (Apache 2.0), bundled in the APK.
- **APK grows by about 29.8 MB** (computed with deflate from the files, no full APK was built): recognizer 18.5, detector 4.5,
  `libonnxruntime.so` 6.3, JNI 0.3, Java 0.1. Under the 40 MB limit, so it is bundled. On the phone the native library is also
  unpacked (`useLegacyPackaging`): about 18.5 MB more installed space than the APK grows.

## Test set and numbers (61 pictures, all-ages only)
Harmonica no Yoru, TRIanThology, YU-RIS SDK sample, Ren'Py "The Question" (English and Japanese), installer dialogs, our test
programs. Expected words: `ocr-expected.tsv`. Pictures are not in git (`/opt/labns/out/tl-ocr/shots`).

| Kind | Pictures | Words the player needs | Other text |
|---|---|---|---|
| choices | 6 | 19/19 | 4/4 |
| dialog boxes | 10 | 17/17 | 14/14 |
| title menus, horizontal | 3 | 14/15 | 3/3 |
| other menus (save, load, settings) | 8 | 10/18 | 15/17 |
| title menu, **vertical** | 3 | **0/12** | |
| text screens | 28 | 1/2 | 33/35 |
| no text | 3 | no menu word invented | |
| all | 61 | 61/83 (61/71 without the vertical menu) | 69/73 |

- Vertical Japanese menus are not read (not asked for). The player needs its hover/key fallback there.
- Misses in horizontal menus are dim grey buttons on a dark picture (Ren'Py's idle buttons, mostly 戻る) and one スタート.
- Small stray lines ("e", "den.") appear on textless art; none matches a menu word.
- **In the lab desktop, the Wine taskbar says スタート.** Give the reader the game area only, or ignore the bottom strip.
- There are no screenshots of choices or menus from commercial engines in this set, apart from the two games above.
  Stylised title menus of several commercial trials were read well in an earlier run (39/43 words); those pictures were
  removed because the titles are not all-ages.

## Time per picture (x86 host, 2.8 GHz Xeon, 4 cores shared with other work, load 6 to 19; the phone differs)
- Median 0.58 s without the second look, 0.9 s over the set with it; a dialog screen alone 0.7 to 0.9 s wall, about 1 s CPU.
- Dark pictures get a second look: 2 to 3.5 s wall, about 3 s CPU. First call adds about 1 s (model load).
- Peak memory of the test JVM: 360 MB (normal picture), 560 MB (dark picture), JVM included. Not measured on Android.

## The second look
Taken when the first found fewer than 3 lines or the picture is dark (mean below 70), unless it is one flat colour: larger
(1600) and brightened (gamma 0.5) for the detector. It adds 6 needed words (55 to 61). Its lines only add places the first
look did not find. An inverted pass found nothing more (tried on the earlier set), so there is none.

## Models compared
On the earlier mixed set of 85 pictures (142 needed words, 102 other), before the 18+ screenshots were removed; detector at
960 or 1280. Sizes are detector + recognizer files.

| Models | MB | Needed | Other | Median s |
|---|---|---|---|---|
| v4 det + Japanese v4 rec (1280) | 14.5 | 101 | 81 | 1.0 |
| v5 det + Japanese v4 rec (1280) | 14.6 | 100 | 77 | 1.2 |
| v5 det + v5 multilingual rec (960) | 21.4 | 114 | 78 | 0.9 |
| v6 small det + v6 small rec (960) | 31.2 | 116 | 86 | 0.9 |
| **v5 det + v6 small rec (960, unclip 1.4)** | 26.1 | 120 of 138 | 88 | 0.7 |

v6 "tiny" has no kana. All are Apache 2.0 (PaddleOCR; ONNX files from RapidOCR's release on ModelScope). Times in this table
were taken at different machine loads. int8/fp16 were not tried: the size is under the limit. ONNX Runtime: 1.20.0 adds 6.7 MB,
1.24/1.25 about 10, 1.32 14; 1.17 is smaller by 0.7 MB but cannot open these model files (IR 10). ncnn and a reduced own build
of ONNX Runtime were not tried. ML Kit is excluded (proprietary).

## Build and CI
- `.github/scripts/fetch-testlab-ocr.sh app/src/main/assets`: models, SHA-256 pinned, single source (ModelScope). A failed
  download fails the APK job; CI caches the files.
- `.github/scripts/fetch-testlab-ocr-jvm.sh`: ONNX Runtime for the host test, SHA-256 pinned, with mirrors. Not a Maven
  dependency: without the jar only `OcrReaderTest.readsMenuWords` is skipped. (Maven Central rate-limits our proxy with 404.)
- Checked here: `OcrReaderTest` 3/3 with the jar, 1 skipped and build successful without it, app Kotlin compiles. Not run: the
  GitHub workflow, a full APK build, a phone.
