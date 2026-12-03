# Twitch GQL, Usher HLS & Anonymous IRC WebSocket Reference (Streamlink / SmartTwitchTV)

Verified live without login using the public Twitch web Client-ID (`kimne78kx3ncx6brgo4mv6wki5h1ko`).

## 1. GQL Endpoint
`POST https://gql.twitch.tv/gql`  
Headers: `Client-ID: kimne78kx3ncx6brgo4mv6wki5h1ko`, `Content-Type: application/json`

### Top Live Streams
```graphql
query {
  streams(first: 24, options: { recommendationsContext: { platform: "web" }, sort: VIEWER_COUNT }) {
    edges {
      node {
        id title viewersCount
        previewImageURL(width: 640, height: 360)
        game { name }
        broadcaster { id login displayName profileImageURL(width: 70) }
      }
    }
  }
}
```
Note: `broadcaster.id` is the numeric Twitch user ID -> store in `Channel.externalUserId` for 7TV/BTTV/FFZ channel emotes!

### Search Channels
```graphql
query($q: String!) {
  searchFor(userQuery: $q, platform: "web") {
    channels {
      items {
        id login displayName profileImageURL(width: 70)
        stream { id title viewersCount previewImageURL(width: 640, height: 360) game { name } }
      }
    }
  }
}
```

### Live Status for Favorite Channels (Single/Batch)
Send GQL query per login (or JSON array batch) using:
```graphql
query($login: String!) {
  user(login: $login) {
    id login displayName profileImageURL(width: 70)
    stream { id title viewersCount previewImageURL(width: 640, height: 360) game { name } }
  }
}
```

### HLS Playback Access Token + Usher Master Playlist
```graphql
query($login: String!) {
  streamPlaybackAccessToken(
    channelName: $login,
    params: { platform: "web", playerBackend: "mediaplayer", playerType: "site" }
  ) { value signature }
}
```
Master HLS URL:
`https://usher.ttvnw.net/api/channel/hls/{login}.m3u8?allow_source=true&allow_audio_only=true&fast_bread=true&p={random6Digits}&player_backend=mediaplayer&sig={signature}&token={urlEncodedValue}`

## 2. Anonymous IRC WebSocket Chat
Endpoint: `wss://irc-ws.chat.twitch.tv:443`
Handshake frames on open:
1. `CAP REQ :twitch.tv/tags twitch.tv/commands`
2. `PASS SCHMOOPIIE`
3. `NICK justinfan{10000..99999}`
4. `JOIN #{lowercaseLogin}`

- Heartbeat: Reply `PONG :tmi.twitch.tv` whenever a line starts with `PING`.
- `PRIVMSG` with IRCv3 tags:
  `@badge-info=...;badges=...;color=#1E90FF;display-name=User;emotes=25:0-4;id=uuid;tmi-sent-ts=1700000000000 :user!user@user.tmi.twitch.tv PRIVMSG #chan :Kappa hello`
- Native Twitch emote CDN URL: `https://static-cdn.jtvnw.net/emoticons/v2/{emoteId}/default/dark/2.0`
- Unescape IRCv3 tag values (`\s` -> space, `\:` -> `;`, `\\` -> `\`).
