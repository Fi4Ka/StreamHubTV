# VK Видео Live API Reference (Distilled from Streamlink `vkvideolive.py` & Live Verification)

Base URL: `https://api.live.vkvideo.ru/v1`  
Required/Recommended Headers:
- `Accept: application/json`
- `Referer: https://live.vkvideo.ru/`
- `User-Agent: Mozilla/5.0 (Android 14; Mobile; StreamHubTV)`

No VK ID authentication is required for public catalog browsing, channel search, online checks, or HLS/DASH playback.

## 1. Top Live Streams Catalog
`GET /v1/catalog/public_video_streams/top/?limit={limit}`  
Fallback / Active catalog: `GET /v1/catalog/public_video_streams/active/?limit={limit}`

Response schema:
```json
{
  "data": {
    "streamBlogs": [
      {
        "blog": {
          "blogUrl": "wadim_game",
          "owner": {
            "id": 19019211,
            "displayName": "Wadim game",
            "nick": "Wadim game",
            "avatarUrl": "https://images.live.vkvideo.ru/user/19019211/avatar"
          }
        },
        "stream": {
          "id": "uuid",
          "title": "Stream title",
          "isOnline": true,
          "previewUrl": "https://images.live.vkvideo.ru/.../preview",
          "startTime": 1796216557,
          "wsChatChannel": "channel-chat:29578273",
          "category": { "title": "МИР ТАНКОВ" },
          "count": { "viewers": 82 }
        }
      }
    ]
  }
}
```

## 2. Channel / Stream Search
`GET /v1/search/public_video_stream/blog/?search_query={urlEncodedQuery}&limit={limit}`

Response schema:
```json
{
  "data": {
    "searchBlogs": [
      {
        "blog": { "blogUrl": "druzhishedota", "owner": { "id": 37301549, "displayName": "druzhishe52", "avatarUrl": "..." } },
        "stream": { "title": "...", "isOnline": true, "previewUrl": "...", "count": { "viewers": 2 }, "category": { "title": "Dota 2" } }
      }
    ]
  }
}
```
Note: `stream` may be null/empty if the channel is currently offline.

## 3. Single Channel Live Status & HLS/DASH Extraction
`GET /v1/blog/{blogUrl}/public_video_stream`

Response schema:
```json
{
  "id": "eb4b62e6-4fc8-44f2-bd87-771cc2e1ebd3",
  "title": "Stream title",
  "isOnline": true,
  "previewUrl": "...",
  "startTime": 1796216495,
  "category": { "title": "Escape from Tarkov" },
  "count": { "viewers": 72 },
  "user": { "id": 9083379, "displayName": "rasty_airsoft", "avatarUrl": "..." },
  "data": [
    {
      "vid": "20072955579095",
      "playerUrls": [
        { "type": "live_hls", "url": "https://.../hls/20072955579095.m3u8/..." },
        { "type": "live_ondemand_hls", "url": "https://.../cmaf/..." },
        { "type": "live_dash", "url": "https://.../dash/.../stream.manifest/..." },
        { "type": "live_playback_hls", "url": "https://.../hls/..._offset_p.m3u8/..." }
      ]
    }
  ]
}
```

## 4. PlaybackSource Selection Priority
Filter out blank URLs and rank available streams for Media3 ExoPlayer:
1. `live_hls` (HLS master adaptive playlist — best stability on Android TV hardware decoders)
2. `live_ondemand_hls` (Low-latency CMAF HLS)
3. `live_dash` (MPEG-DASH fallback)
4. `live_playback_hls` (HLS with DVR offset)
5. `live_playback_dash` (DASH with DVR offset)

Headers to attach when loading `.m3u8` / `.manifest`:
- `Referer: https://live.vkvideo.ru/{blogUrl}`
- `Origin: https://live.vkvideo.ru`
