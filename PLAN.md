# StreamHub TV — План разработки мультиплатформенного ТВ-хаба (Android TV / AOSP)

Целевые площадки: **VK Видео Live**, **Twitch**, **Kick** + живой чат с эмоутами **7TV / BTTV / FFZ**.  
Целевые устройства: Android TV, Google TV, YaOS (Яндекс), Салют ТВ (Сбер), слабые ТВ-приставки (1.5–2 ГБ ОЗУ, без Google Play Services).

## 1. Архитектура Gradle-модулей

| Модуль | Ответственность |
|---|---|
| `:core:domain` | Единые доменные модели (`Platform`, `Channel`, `StreamInfo`, `PlaybackSource`, `ChatMessage`, `Emote`, `FavoriteChannel`), контракты `StreamPlatformProvider` и `FavoritesRepository` (чистый Kotlin JVM модуль). |
| `:core:storage` | Локальное хранилище (Room + DataStore Preferences) для избранных каналов, истории и настроек без обязательного логина. |
| `:core:network` | Настроенный `OkHttpClient`, управление cookies, базовый WebSocket-клиент, JSON-сериализация. |
| `:core:player` | Обертка над `androidx.media3` (ExoPlayer): HLS/DASH, выбор качества потока, настройки буфера под слабые приставки, статистика кадров (Stats for Nerds). |
| `:core:emotes` | Загрузка, дисковый/memory-кэш и рендеринг 7TV v3 / BTTV / FFZ с режимами производительности (`ANIMATED`, `STATIC`, `DISABLED`) и ограничением FPS. |
| `:core:chat-ui` | Compose-оверлей чата (боковой и полупрозрачный поверх видео, размер шрифта, быстрое скрытие с пульта). |
| `:provider:vkvideo` | Реализация `StreamPlatformProvider` для VK Видео Live (MVP #1). |
| `:provider:twitch` | Реализация `StreamPlatformProvider` для Twitch (MVP #2). |
| `:provider:kick` | Реализация `StreamPlatformProvider` для Kick (MVP #3, через публичные/официальные API). |
| `:feature:companion` | Встроенный локальный HTTP/WebSocket-сервер (Ktor CIO) + одностраничная веб-панель управления со смартфона по QR-коду. |
| `:app-tv` | ТВ-приложение на Jetpack Compose for TV (`androidx.tv.material3`): «Сейчас в эфире», «Избранное», поиск, экран плеера, настройки, D-Pad навигация. |

## 2. Open-Source референсы (доноры идей и протоколов)

1. `android/tv-samples` (JetStream) — каркас Compose for TV, D-Pad фокус, навигация.
2. `yuliskov/SmartTube` — буферизация ExoPlayer для 1.5–2 ГБ ОЗУ, AFR, GMS-free практики.
3. `flex3r/DankChat` — 7TV v3 / BTTV / FFZ, бейджи, WebSocket/IRC, кэширование WebP/GIF.
4. `tommyxchow/frosty` — UX мульти-эмоут чата, zero-width emotes, фильтрация спама.
5. `fgl27/SmartTwitchTV` — Twitch GQL/Usher HLS, оверлей чата поверх видео.
6. `streamlink/streamlink` — актуальные протоколы извлечения HLS-манифестов.
7. `TeamNewPipe/NewPipe` (NewPipeExtractor) — изоляция провайдеров площадок.

## 3. Роли и правила разработки

Правила зафиксированы в `.agent/rules/`:
- `strict-scope.md` — изоляция изменений по модулям, согласование правок `:core:domain`.
- `no-gms.md` — строгий запрет `com.google.android.gms.*` и `com.google.firebase.*` (проверяется Gradle-задачей `verifyNoGms`).
- `verification-gate.md` — закрытие задач только после успешных `assembleDebug`, `testDebugUnitTest`, `detekt` и `verifyNoGms`.
- `reference-driven-coding.md` — опора на локальные выжимки из доноров перед реализацией парсеров и резолверов.
- `roles.md` — границы 5 ролей (`Architect & Repo Lead`, `TV UI & Player Engineer`, `Platform Extractor Engineer`, `Emotes & Companion Engineer`, `QA & Build Guard`).

## 4. Фазы разработки

### Фаза 0. Инициализация и каркас
- [x] Инициализация многомодульной структуры Gradle (`:core:*`, `:provider:*`, `:feature:companion`, `:app-tv`)
- [x] Контракты `:core:domain` и локальное хранилище Room + DataStore (`:core:storage`)
- [x] Базовый ТВ-каркас `:app-tv` на Jetpack Compose for TV (сетки «В эфире» и «Избранное», поиск, настройки, D-Pad навигация)
- [x] Правила `.agent/rules/`, Gradle-проверка `verifyNoGms`, `detekt` и GitHub Actions CI

### Фаза 1. MVP №1 — VK Видео Live + Базовый плеер
- [x] `:provider:vkvideo`: каталог топ-стримов, поиск, статус избранных, извлечение HLS/DASH (`docs/references/vkvideo-live.md`)
- [x] `:core:player`: Media3 ExoPlayer с профилем буфера для слабых приставок, выбор качества, Stats for Nerds (`docs/references/smarttube-player.md`)
- [x] `:app-tv`: живые данные VK Видео Live на главном экране и в поиске, воспроизведение в плеере

### Фаза 2. Живой чат + 7TV / BTTV / FFZ
- [x] `:core:emotes`: резолвер 7TV v3 / BTTV / FFZ, дисковый/memory-кэш и переключатель режима производительности (`docs/references/dankchat-emotes.md`)
- [x] `:provider:vkvideo`: Centrifugo WebSocket чат + история и маппинг нативных смайлов в единую модель `:core:domain` (`docs/references/vkvideo-chat.md`)
- [x] `:core:chat-ui` + `:app-tv`: боковой и полупрозрачный оверлей чата с рендерингом смайлов/бейджей и быстрым переключением с пульта

### Фаза 3. QR-Компаньон для смартфона
- [x] `:feature:companion`: Ktor CIO HTTP/WebSocket сервер в локальной Wi-Fi сети, 4-значный PIN, ZXing QR-матрица в настройках ТВ
- [x] Веб-панель (одностраничный HTML/JS в `assets/companion/index.html` без внешних CDN): добавление каналов по ссылке/нику, удалённый поиск/открытие на ТВ, экспорт/импорт JSON-бэкапа, токены чата

### Фаза 4. Мультиплатформенность — Twitch и Kick + P1/P2 релизная полировка
- [x] `:provider:twitch`: HLS (GQL/Usher), поиск, проверка онлайна, анонимный IRCv3 WebSocket чат (`docs/references/twitch-gql-irc.md`)
- [x] `:provider:kick`: каталог, поиск, HLS воспроизведение и Pusher WebSocket чат через публичные API (`docs/references/kick-api.md`)
- [x] `:app-tv` + P1/P2: параллельный `supervisorScope` опрос площадок, объединённая лента с бейджами и фильтрами (VK / Twitch / Kick), батчинг чата 150ms, авто-Low-RAM Media3 (`12 МБ` буфер + `1080p60/30`), auto-hide HUD 5с, R8 `assembleRelease` + `lintDebug` в CI

### Фаза 5. Отправка чата со смартфона + Автофреймрейт (AFR)
- [x] `:provider:vkvideo`, `:provider:twitch`, `:provider:kick`: `sendChatMessage(...)` с защитой от CRLF/JSON-инъекций и маппингом ошибок
- [x] `:feature:companion`: `activeChannel` в `/api/state`, `POST /api/chat/send` (PIN + Host/Origin + лимит 500 символов) и карточка «Написать в чат ТВ» в `assets/companion/index.html`
- [x] `:core:player` + `:app-tv`: SmartTube-стиль **AFR** (`DisplayRefreshMatcher` + `AutoFrameRateApplier` без понижения разрешения, авто-восстановление при выходе из плеера, переключатель в Настройках и строка `AFR` в Stats for Nerds)

### Фаза 6. Релиз `v1.0.0` — Безопасность, Low-RAM полировка и флагманские фичи
- [x] `v0.9.1`: фикс Multistream (`AudioFocus`, `MediaSession`, жёсткий лимит `720p30`, lifecycle `ON_STOP`/`ON_START`), fail-closed OTA (обязательный `SHA256SUMS.txt` + проверка подписи APK), deadline Sleep Timer, corruption handlers DataStore, startup DoH + `evictAll`, Companion WS hardening
- [x] `v0.9.5`: постоянный `Row` без пересоздания `SurfaceView`, Audio-Only, Resize (`FIT`/`ZOOM`/`FILL`), OLED Pixel-Shift, анти-спам `×N` в чате, per-IP `PinGuard`, двухфазный поиск для YaOS/Salyut TV
- [x] `v1.0.0-rc1`: **Multistream 2.0** (`80/20 PiP` ↔ `50/50 Split`, `⇄ Поменять`, **Co-Stream Sync** `Sync −1с` / `Авто Sync` по HLS PDT), **Unified Cross-Chat** (`[VK]`/`[TTV]`/`[KICK]`), **DVR Rewind 30с**, **`DynamicsProcessing` лимитер**, **Raid Radar & Event Pill**
- [x] `v1.0.0` Final: **Zero-RAM Phone Offload Mode** (ретрансляция чата на телефон + очистка кэша ОЗУ ТВ), обновлённый диванный пульт, **Offline QR Passport (`SHP1:`)**, **`↩ Пред. канал`**, **Deep Links (`streamhub://watch/...`)**, полка **Android TV Home Screen** (`androidx.tvprovider`, GMS-free), R8-фикс `CompanionModuleFunction` для Ktor 3

### Фаза 7 (`v1.1.0`). Паритет с топ-аналогами и 60fps TV UI
- [x] **7.1. 60fps TV UI & Zero-Jank Compose**
  - Генерация **Baseline Profiles** (`:baselineprofile`) и `ProfileInstaller` для мгновенного холодного старта и плавного скролла 60fps без JIT-фризов
  - Аннотации `@Immutable` / `@Stable` на UI-моделях, стабильные `key` + `contentType` в `LazyRow`/`LazyColumn`, точный Coil `Size(widthPx, heightPx)` под превью-карточки, `graphicsLayer` для фокуса и OLED Pixel-Shift, изоляция рекомпозиций чата и таймера сна
- [x] **7.2. VOD (записи стримов) + синхронизированный чат в записи + Клипы**
  - `:core:domain`: модели `VodInfo`, `ClipInfo`, `VodChatMessage` и опциональные методы `getChannelVods`, `resolveVodSources`, `fetchVodChatChunk`, `getChannelClips` в `StreamPlatformProvider`
  - `:provider:twitch` / `:provider:vkvideo` / `:provider:kick`: загрузка списка VOD и клипов канала, резолв HLS/MP4 потоков и чанковая подгрузка истории чата по таймкоду (`contentOffsetSeconds`)
  - `:core:player` + `:core:storage` + `:app-tv`: D-Pad seek-bar (`±10с / ±60с`), сохранение позиции просмотра VOD в Room (`vod_progress`), синхронизированный replay-чат (с поддержкой seek и 7TV/BTTV/FFZ эмоутов), экран карточки канала со вкладками «Эфир / Записи / Клипы»
- [ ] **7.3. OAuth-логин по QR / Device Code Flow + автоимпорт подписок**
  - Реализация стандартного **OAuth 2.0 Device Authorization Grant (RFC 8628)** (QR-код + короткий код активации на экране ТВ + безопасный поллинг с `interval`/`slow_down`/`expired_token`) и OAuth-callback через локальный Компаньон для площадок без Device Flow
  - Шифрованное хранение `access_token` / `refresh_token` в `AndroidKeyStore` (AES-GCM) с автоматическим обновлением токена
  - Автоматический одноразовый или регулярный **импорт подписок (`Followed Channels`)** в локальное Избранное (без дублей) и автоматическое подключение токена к отправке сообщений в чат (без ручного копирования токенов)
- [ ] **7.4. Управление рекламными вставками (Ad-Break UX + пользовательский HLS Proxy/Relay)**
  - **Ad-Break Smart UX (встроенно):** распознавание HLS-меток `EXT-X-DATERANGE` / SCTE-35 (`stitched-ad`) в Media3 → настраиваемый **Auto-Mute / приглушение громкости** и индикатор паузы с мгновенным возвратом звука после завершения вставки; автопереключение звука на 2-е окно в Multistream
  - **Пользовательский HLS Proxy / Relay URL (BYO Proxy):** настройка собственного self-hosted HTTP/HLS прокси-релея (по платформам, через Настройки ТВ или Компаньон) с валидацией URL и автоматическим fallback на прямой поток при сбое прокси (без захардкоженных сторонних серверов и без обхода DRM/paywall/CAPTCHA)
