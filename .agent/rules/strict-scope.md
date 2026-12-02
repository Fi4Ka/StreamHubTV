# Strict Scope Rule

1. Every task or agent MUST modify files strictly inside its assigned Gradle module(s).
2. Cross-module contract changes in `:core:domain` require explicit architectural review and approval before editing, because all `:provider:*`, `:feature:*`, and `:app-tv` modules depend on it.
3. Do NOT import platform-specific classes (`:provider:vkvideo`, `:provider:twitch`, `:provider:kick`) directly inside UI screens or `:core:player` — depend only on `:core:domain` interfaces (`StreamPlatformProvider`, `FavoritesRepository`, etc.).
4. Keep `:core:domain` pure Kotlin JVM (no Android framework dependencies) so domain contracts and business logic remain fast to test and platform-independent.
