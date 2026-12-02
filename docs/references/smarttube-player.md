# SmartTube & Media3 ExoPlayer Reference (Android TV 1.5–2 GB RAM Tuning)

Distilled practices from `yuliskov/SmartTube` and AndroidX Media3 `1.5.1` for low-RAM TV sticks (Mi TV Stick, SberBox, YaOS TVs, AOSP boxes).

## 1. Buffer Profiles (`DefaultLoadControl`)
| Profile | `minBufferMs` | `maxBufferMs` | `bufferForPlaybackMs` | `bufferForPlaybackAfterRebufferMs` | Target Hardware |
|---|---|---|---|---|---|
| `LOW_RAM_1_5GB` | 8,000 | 15,000 | 1,500 | 3,000 | 1.5–2 GB RAM TV sticks (avoids OOM / LMK kills) |
| `BALANCED` | 15,000 | 30,000 | 2,000 | 4,000 | Standard 2–4 GB Android TV / Google TV |
| `LOW_LATENCY` | 4,000 | 10,000 | 1,000 | 2,000 | Low-latency live chat interaction on fast Wi-Fi/Ethernet |

Additional `DefaultLoadControl` tuning:
- `setPrioritizeTimeOverSizeThresholds(true)` for live streams so buffer durations take precedence cleanly.
- `setBackBuffer(5_000, false)` on low-RAM devices to cap retained decoded history.

## 2. Quality Selection (`TrackSelectionParameters`)
Adaptive HLS/DASH streams expose video track groups via `player.currentTracks`.
We present a TV-friendly list of quality presets plus **Auto**:
- **Auto** — clears `TrackSelectionOverride` and resets `maxVideoHeight = Int.MAX_VALUE`.
- **Specific height / track** (e.g., `1080p60`, `1080p`, `720p60`, `720p`, `480p`, `360p`) — applies `TrackSelectionParameters.Builder.setMaxVideoSize(Int.MAX_VALUE, targetHeight)` or exact `TrackSelectionOverride(group.mediaTrackGroup, trackIndex)` so Media3 switches cleanly without restarting the player.

## 3. Stats for Nerds Telemetry
Collected via `AnalyticsListener` + 1-second polling coroutine while overlay is visible:
- Video resolution (`videoFormat.width x videoFormat.height`) and frame rate (`videoFormat.frameRate`)
- Video/Audio codecs (`videoFormat.codecs`, `audioFormat.codecs`)
- Current video bitrate (`videoFormat.bitrate / 1000` kbps)
- Dropped video frames (`totalDroppedFrames` accumulated from `onDroppedVideoFrames`)
- Buffer ahead (`(player.bufferedPosition - player.currentPosition).coerceAtLeast(0L)` ms)
- Playback state (`IDLE`, `BUFFERING`, `READY`, `ENDED`)

## 4. Lifecycle Safety
- Always release `ExoPlayer` in `DisposableEffect.onDispose` and pause on `ON_STOP` to prevent audio continuing after pressing Home on the TV remote.
- Keep screen awake (`FLAG_KEEP_SCREEN_ON` or `keepScreenOn = true` on `PlayerView`) only while playback is active.
