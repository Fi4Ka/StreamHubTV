# VK Видео Live Chat & Centrifugo WebSocket Reference

Verified live against `api.live.vkvideo.ru/v1` and `pubsub.live.vkvideo.ru` without VK ID login.

## 1. Endpoints
1. **Anonymous WebSocket JWT Token**:
   `GET https://api.live.vkvideo.ru/v1/ws/connect`
   Response: `{"token": "<jwt>"}`
2. **Channel Metadata (`wsChatChannel`)**:
   `GET https://api.live.vkvideo.ru/v1/blog/{blogUrl}/public_video_stream`
   Contains `wsChatChannel` (e.g., `"channel-chat:29567182"`).
3. **Recent Chat History (Backfill + Fallback Polling)**:
   `GET https://api.live.vkvideo.ru/v1/blog/{blogUrl}/public_video_stream/chat?limit=25`
   Response: `{"extra": {...}, "data": [ ...messages... ]}`
4. **Centrifugo WebSocket Endpoint**:
   `wss://pubsub.live.vkvideo.ru/connection/websocket`
   Headers: `Origin: https://live.vkvideo.ru`, `User-Agent: Mozilla/5.0 ...`

## 2. Centrifugo JSON Protocol Flow
1. On WebSocket open, send connect frame (NDJSON — single line JSON):
   `{"connect":{"token":"<jwt>","name":"js"},"id":1}`
2. Upon receiving connect reply (`id: 1`), send subscribe frame:
   `{"subscribe":{"channel":"<wsChatChannel>"},"id":2}`
3. Heartbeat / Ping:
   Centrifugo v4+ sends `{}` (empty JSON object) as server ping; reply immediately with `{}` to keep connection alive!
4. Incoming chat publication frames:
   Centrifugo may deliver newline-separated JSON frames in a single text message (`text.lineSequence()`).
   A chat publication looks like:
   ```json
   {
     "push": {
       "channel": "channel-chat:29567182",
       "pub": {
         "data": {
           "type": "message",
           "data": {
             "id": 734260385,
             "createdAt": 1796220429,
             "isDeleted": false,
             "author": { ... },
             "data": [ ...blocks... ]
           }
         }
       }
     }
   }
   ```
   (Some events wrap under `result.data.data` in older Centrifugo v2 style; parser should handle both `push.pub.data` and `result.data.data`!)

## 3. Chat Message Block Parsing (`message.data[]`)
- `type == "text"`:
  - `content` is often a JSON-encoded tuple string like `"[\"Привет чат\",\"unstyled\",[]]"` -> parse first string element if it starts with `[`, otherwise use `content` directly.
  - Ignore empty blocks with `modificator == "BLOCK_END"`.
- `type == "smile"`:
  - Native VK Видео Live emote: `id`, `name`, `mediumUrl` (fallback `smallUrl` / `largeUrl`), `isAnimated`.
  - Append `:name:` or `name` to message text and add an `Emote(provider = EmoteProvider.NATIVE, ...)` to `ChatMessage.emotes`!
- `type == "mention"` / `type == "link"`:
  - Extract `displayName` or `content` or `url`.
- **Badges**:
  - Map `author.roles[]` and `author.badges[]` (`id`, `name`, `smallUrl` / `mediumUrl`) into `ChatBadge`.
- **Author Colors**:
  - Map `author.nickColor` (0..15) to a readable high-contrast palette for dark TV backgrounds.

## 4. Resilience
- Fetch recent chat history first so the TV chat is populated immediately on stream open.
- Connect Centrifugo WebSocket for real-time messages; deduplicate by message `id`.
- On WebSocket failure/disconnect, reconnect with exponential backoff (2s -> 5s -> 10s) and optionally poll chat history as a graceful fallback if WS cannot connect.
