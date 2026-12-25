# VNlator test suite: agent handoff

- Three repositories: `VNlator-Ludashi` (the app), `VNlator-Test-Suite` (this one), `VNlator-Compatibility-list` (data).
- This is the only implementation of the test suite. Builds for the phone run only in GitHub Actions, never on the
  owner's device. No tokens or keys in the repository. Do not commit downloaded or built files (models, APKs, archives).
- This repository is public: no logs of the owner, no screenshots of games, no personal data.
- Build and package: see README.md.

## The contract
`api/src/main/kotlin/com/winlator/cmod/suite/SuiteApi.kt` is the same file as
`app/src/main/java/com/winlator/cmod/suite/SuiteApi.kt` in the app, byte for byte (CI compares them with the app's work
branch). The app implements `SuiteHost`, `HostGame`, `RunningGame`; the suite `TestSuite`, `SuiteScreen`,
`SuiteSession`.
- Change it only together with the app: first push the app's copy, then this one.
- A change that can break either side raises `SuiteApi.VERSION`. The app loads only a suite of its own VERSION (the
  manifest's `api`), so after a raise users need a new app build and a new suite release; old apps keep their old suite.

## Rules of a downloaded package
- **No `R` and no `strings.xml`**: resources of the package do not exist at run time. Texts are in `Texts.kt` (English
  and Portuguese), popups are `SuiteHost.info`/`confirm` (never an `AlertDialog`), the theme is `Theme.kt`.
- No import of `com.winlator.cmod.*` except `com.winlator.cmod.suite.*`.
- Kotlin, AndroidX, Compose and org.json are the app's: `compileOnly`, same versions as the app (`suite/build.gradle`).
  A new library must be `implementation` and is then packaged; `check-package.sh` lists what is allowed.
- Use only Compose and AndroidX calls the app's build has (it is not minified, so all of a library it uses is there).

## Code (`suite/src/main/kotlin/com/vnlator/suite`)
| Files | What |
|---|---|
| `Suite` | entry point; watchdog answers |
| `TestScreen`, `TestLabScreens`, `Theme`, `Texts` | setup, progress and results screens; between two games |
| `TestSession` | one start of a game: pictures, player, input, result |
| `SessionHud`, `ManualControl` | diagnostic display (what the reader saw, aim, pointer, hang signs) and the user's hand on the mouse; every touch goes to `SessionHud.handleTouch` first |
| `RunController`, `TestRun`, `RunStore` | the run on disk (the app restarts after every game), settings and saves |
| `AutoPlayer`, `Choices`, `HoverProbe`, `PlayerWords`, `WordSplit`, `ScreenAnalysis`, `EngineSkip` | playing without a person (no Android code); choices, skipping (Ctrl, else clicking), a story recognised from its words, save, load and settings screens left |
| `EndRules`, `HangWatch`, `CrashFacts` | when a start is over: crash lines of Wine, winedbg, error boxes, deadlocks, a picture that stands (`StillPicture` leaves the mouse pointer out) |
| `MovieJudge`, `MoviePicture`, `MovieLog`, `OpenMovies`, `MovieReads`, `GameSignals` | movies (Wine's log, open or just read files of engines with their own player, else the picture alone), message boxes, CPU and threads, frame rate |
| `Ocr*` | text reader (lab/ocr.md) |
| `TestReport`, `ReportZip`, `Status`, `Json` | the report |

`lab/` runs the player against real games on Linux (needs the app repository's `tools/vnlab`, see `lab/play.sh`).
`RealMovieTest` (skipped without `VN_MOVIES`/`VN_STILLS`) plays real movie files and screenshots to the player.
Dark or locked screen, pause and "play myself" stop all clocks; after "play myself"
`AutoPlayer.reset()` looks at the screen afresh.

Not yet run on a phone.
