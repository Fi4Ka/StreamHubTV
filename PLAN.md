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
