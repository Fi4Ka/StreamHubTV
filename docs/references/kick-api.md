# Kick Public JSON API & Pusher WebSocket Chat Reference

Verified live using standard public JSON endpoints (no Cloudflare/anti-bot bypass).

## 1. HTTP JSON Endpoints
Headers: `Accept: application/json`, `User-Agent: Mozilla/5.0 (Linux; Android 14; Android TV) StreamHubTV/0.4`

- **Featured / Top Live Streams**:
  - `GET https://kick.com/stream/featured-livestreams/ru`
  - `GET https://kick.com/stream/livestreams/en?limit=24&sort=desc`
  Response: `{ "data": [ { "id": 141667906, "session_title": "...", "viewer_count": 1489, "thumbnail": { "url": "..." }, "categories": [{ "name": "..." }], "channel": { "id": 668, "user_id": 676, "slug": "preme", "playback_url": "https://...m3u8?token=...", "user": { "username": "preme", "profile_pic": "..." } } } ] }`
- **Single Channel (Live Status + Playback URL + Chatroom ID + User ID)**:
  - `GET https://kick.com/api/v2/channels/{slug}`
  Response contains: `id` (channelId), `user_id` (store in `Channel.externalUserId` for 7TV `/v3/users/kick/{user_id}`!), `slug`, `playback_url` (direct HLS `.m3u8`), `chatroom.id`, `livestream` (`is_live`, `session_title`, `viewer_count`, `thumbnail.url`, `categories[0].name`), `user.username`, `user.profile_pic`.
- **Recent Chat Messages**:
  - `GET https://kick.com/api/v2/channels/{channelId}/messages`
  Response: `{ "data": { "messages": [ { "id": "...", "content": "...", "created_at": "...", "sender": { "id": 123, "username": "user", "identity": { "color": "#53FC18", "badges": [...] } } } ] } }`
- **Search**:
  - Match direct slug via `GET https://kick.com/api/v2/channels/{normalizedSlug}` + filter live catalog entries matching query (gracefully degrades if rate-limited/403).

## 2. Pusher WebSocket Live Chat
- Endpoint: `wss://ws-us2.pusher.com/app/32cbd69e4b950bf97679?protocol=7&client=js&version=8.4.0-rc2&flash=false`
- Subscribe frame on `pusher:connection_established`:
  `{"event":"pusher:subscribe","data":{"auth":"","channel":"chatrooms.{chatroomId}.v2"}}`
- Ping/Pong: Reply `{"event":"pusher:pong","data":{}}` when receiving `pusher:ping`.
- Incoming chat message event: `event == "App\\Events\\ChatMessageEvent"`, where `data` is a JSON-encoded string containing `{ "id", "content", "created_at", "sender": { "username", "identity": { "color", "badges": [...] } } }`.
- Native Kick emote syntax in `content`: `[emote:{id}:{name}]` -> replace with `{name}` and attach `Emote(id = id, code = name, provider = EmoteProvider.NATIVE, imageUrl = "https://files.kick.com/emotes/$id/fullsize")`.
