# Verification Gate Rule

A task or PR may ONLY be marked complete after passing all checks in the terminal:

1. `./gradlew verifyNoGms` — guarantees zero Google Play Services / Firebase dependencies.
2. `./gradlew testDebugUnitTest` (and `:core:domain:test`) — all unit tests pass.
3. `./gradlew detekt` — static analysis passes without errors.
4. `./gradlew :app-tv:assembleDebug` — full Android TV debug APK builds cleanly.

Never claim a build or test passed without running the command and checking its exit code.
