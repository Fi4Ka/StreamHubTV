# Emotes Reference: 7TV v3, BetterTTV, FrankerFaceZ (Distilled from DankChat & Frosty)

## 1. 7TV v3 API
- **Global emote set**: `GET https://7tv.io/v3/emote-sets/global`
- **Channel emote set (by Twitch ID)**: `GET https://7tv.io/v3/users/twitch/{twitchUserId}` -> `emote_set.emotes[]`
- **Direct emote set**: `GET https://7tv.io/v3/emote-sets/{emoteSetId}`

### 7TV Emote JSON fields
```json
{
  "id": "01FCY771D800007PQ2DF3GDTN6",
  "name": "RainTime",
  "flags": 1,
  "data": {
    "id": "01FCY771D800007PQ2DF3GDTN6",
    "name": "RainTime",
    "flags": 256,
    "animated": true,
    "host": {
      "url": "//cdn.7tv.app/emote/01FCY771D800007PQ2DF3GDTN6",
      "files": [
        { "name": "1x.webp", "format": "WEBP" },
        { "name": "2x.webp", "format": "WEBP" },
        { "name": "2x_static.webp", "format": "WEBP" }
      ]
    }
  }
}
```
- **Zero-Width flag**: `(emote.flags and 1) != 0 || (emote.data.flags and 256) != 0`
- **URL construction**:
  - Prefix `"https:"` if `host.url` starts with `"//"`.
  - Preferred size for 1080p TV: `2x.webp` (fallback `1x.webp` or first WEBP/PNG file).
  - For `EmotePerformanceMode.STATIC`: prefer `2x_static.webp` / `1x_static.webp` if present in `files`, otherwise `2x.png` / `2x.webp` decoded as static frame.

## 2. BetterTTV (BTTV) v3 API
- **Global emotes**: `GET https://api.betterttv.net/3/cached/emotes/global` -> array of `{ "id": "...", "code": ":tf:", "imageType": "png"|"gif"|"webp", "animated": false, "modifier": false }`
- **Channel emotes (Twitch)**: `GET https://api.betterttv.net/3/cached/users/twitch/{twitchUserId}` -> `channelEmotes[]` + `sharedEmotes[]`
- **CDN URL**:
  - Animated/Default: `https://cdn.betterttv.net/emote/{id}/2x.webp` (or `2x.{imageType}`)
  - Static: `https://cdn.betterttv.net/emote/{id}/static/2x.webp` (or `2x.png` when non-animated)

## 3. FrankerFaceZ (FFZ) v1 API
- **Global emotes**: `GET https://api.frankerfacez.com/v1/set/global` -> `default_sets[]` + `sets.{setId}.emoticons[]`
- **Channel emotes (Twitch)**: `GET https://api.frankerfacez.com/v1/room/id/{twitchUserId}` -> `sets.{room.set}.emoticons[]`
- **CDN URL**: Pick `urls["2"] ?: urls["1"] ?: urls["4"]`, prepend `"https:"` if starting with `"//"`.
- `animated` URLs if present in `animated["2"]` (optional).

## 4. Low-RAM TV Caching Strategy (1.5–2 GB RAM)
- Persist fetched global JSON payloads in `cacheDir/emotes/` with a 6-hour TTL to avoid repeated downloads on TV startup.
- Keep in-memory lookup map bounded (`ConcurrentHashMap<String, Emote>`).
- Priority when emote codes collide: **Native platform emote > Channel 7TV/BTTV/FFZ > Global 7TV > Global BTTV > Global FFZ**.
- Zero-width emotes (from Frosty): attach onto the immediately preceding emote token so UI can stack them inside a single `Box` overlay!
