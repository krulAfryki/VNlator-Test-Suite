# VNlator test suite: agent handoff

- Three repositories: `VNlator-Ludashi` (the app), `VNlator-Test-Suite` (this one), `VNlator-Compatibility-list` (data).
- **No implementation yet.** The owner names the changes to the suite first; do not move or write code before that.
- The current suite is in the main repository: `app/src/main/java/com/winlator/cmod/testlab`, its unit tests, the lab
  harness `tools/vnlab/testlab` and the notes in `project-management/COMPAT_TEST_MODE.md`.
- Builds run only in GitHub Actions, never on the owner's device. No tokens or keys in the repository or in the app.
- Do not commit downloaded or built files (text reader models, APKs, archives).
- This repository is public: no logs of the owner, no personal data.
