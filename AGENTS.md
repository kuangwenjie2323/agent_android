# AgentWeb Android

Read [DESIGN.md](DESIGN.md) before editing user interfaces. Follow the
[Material 3 canonical layouts](https://m3.material.io/foundations/layout/canonical-examples/overview)
and [Apple layout guidance](https://developer.apple.com/design/human-interface-guidelines/layout)
for the specific decisions described there. Keep native Android system behavior.

## Local preview and handoff

- Check the current branch, uncommitted edits and connected devices first. Use a
  separate worktree for the review branch if the local checkout has other work.
- The client lives in `:native`. Use JDK 21, Android SDK 36 and Build Tools 36.1.0.
  Run `bash scripts/preview-android.sh` from the repository root to run JVM tests,
  Android lint, build and launch the opt-in debug package on an authorized device.
  Set `ANDROID_SERIAL` if several devices are connected. On Windows use Git Bash
  or run the same Gradle tasks with gradlew.bat and verify the package before installation.
- Use `-PuiPreview=true` for side-by-side testing. Only install
  `com.karewinkcloud.agentweb.client.preview`. Leave the installed client, accounts,
  device resolution, density, lock settings and unrelated applications untouched.
  Never uninstall a conflicting build automatically. Report the signing mismatch.
- The preview has separate storage. Both clients register the existing browser
  callback. Choose AgentWeb Preview for its own sign-in and avoid changing defaults.
  Do not copy credentials. Keep local screenshots, screen dumps, logs and keys out of Git.
- Exercise the acceptance checks in DESIGN.md. Inspect the actual screen after
  each interaction. Keep live task submissions, paid generation and interruption
  of existing work out of smoke tests. Use a dedicated test conversation or fixture.
- Report which checks ran, failures and any unverified states. Keep changes on
  the review branch until the user accepts the result.
