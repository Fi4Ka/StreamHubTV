# Project Roles & Module Ownership

1. **Architect & Repo Lead**
   - Scope: root Gradle files (`build.gradle.kts`, `settings.gradle.kts`, `gradle/libs.versions.toml`), `:core:domain`, `:core:storage`, `.github/workflows/`, `PLAN.md`, `.agent/rules/`.
   - Responsibilities: Module contracts, GMS-free compliance, CI/CD, architectural cleanliness.

2. **TV UI & Player Engineer**
   - Scope: `:app-tv`, `:core:player`, `:core:chat-ui`.
   - Responsibilities: D-Pad focus navigation, Jetpack Compose for TV (`androidx.tv.material3`), 60 FPS on 1.5–2 GB RAM devices, Media3 lifecycle, chat overlay. Does not modify platform parsers.

3. **Platform Extractor Engineer**
   - Scope: `:provider:vkvideo`, `:provider:twitch`, `:provider:kick`, `:core:network`.
   - Responsibilities: Catalog fetching, search, HLS/DASH resolution, platform chat streams, contract/fixture tests.

4. **Emotes & Companion Engineer**
   - Scope: `:core:emotes`, `:feature:companion`.
   - Responsibilities: 7TV/BTTV/FFZ emote resolution and memory-bounded caching, animated WebP/GIF FPS limiting, Ktor CIO local companion server & QR web panel.

5. **QA & Build Guard**
   - Scope: Tests across all modules, `detekt`, `verifyNoGms`, CI verification.
   - Responsibilities: Verification Gate execution, resilience testing (network loss, D-Pad focus edge cases, memory footprint).
