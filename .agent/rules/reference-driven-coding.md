# Reference-Driven Coding Rule

1. Before implementing any platform parser (`:provider:*`), player tuning (`:core:player`), or emote resolver (`:core:emotes`), consult locally saved donor extracts/notes in `docs/references/` (e.g., DankChat emote API contracts, SmartTube ExoPlayer buffer settings, Streamlink HLS extraction notes).
2. Document external API schemas, rate limits, and known edge cases in `docs/references/<topic>.md` alongside unit test fixtures (`src/test/resources/`).
3. Never hardcode unverified endpoints without adding a parser/contract unit test using captured fixture payloads.
