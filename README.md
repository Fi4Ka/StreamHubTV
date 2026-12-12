# StreamHub TV

Мультиплатформенный ТВ-хаб для просмотра стримов на **Android TV**, **Google TV**, **YaOS (Яндекс)** и **Салют ТВ (Сбер)**.  
Полностью **GMS-free** (без Google Play Services / Firebase) и оптимизирован под бюджетные ТВ-приставки с **1.5–2 ГБ ОЗУ**.

## Возможности

- **3 площадки без обязательного входа**:
  - **VK Видео Live** — каталог топ-стримов, поиск, проверка онлайна избранных, HLS/CMAF/DASH, живой Centrifugo WebSocket чат с нативными WebP-смайлами и бейджами.
  - **Twitch** — GQL каталог/поиск/онлайн, Usher HLS `.m3u8`, анонимный IRCv3 WebSocket чат (`justinfan`) с нативными и сторонними смайлами.
  - **Kick** — публичные JSON API каталога и каналов, HLS `playback_url`, Pusher WebSocket чат с нативными смайлами `[emote:id:name]`.
- **Единая лента «Сейчас в эфире»** — параллельный опрос всех площадок (`supervisorScope`), round-robin интерливинг и D-Pad фильтры (`Все / VK / TTV / KICK`).
- **Живой чат + 7TV / BTTV / FFZ**:
  - Глобальные и канальные наборы (включая zero-width наложения), дисковый кэш (TTL 6 ч), 150ms батчинг сообщений и лимит буфера `150` сообщений.
  - Режимы отображения с пульта: **Оверлей / Боковая панель / Скрыт** (быстрый шорткат `D-Pad →` при скрытом HUD) + режимы смайлов (`Анимированные / Статичные / Отключены`).
- **Media3 (ExoPlayer) под ТВ-приставки**:
  - Автоопределение low-RAM устройств (`<= 2.2 ГБ ОЗУ`), ограничение буфера `12 МБ` (`LOW_RAM_1_5GB`) и `backBufferMs = 0` для live.
  - Выбор дорожек качества с разделением FPS (`1080p60` / `1080p30` / `720p60` / `720p` / `Авто`), **Автофреймрейт (AFR)** (`Display.Mode` с сохранением физического разрешения и возвратом при выходе), 5-секундный auto-hide HUD и **Stats for Nerds** (`TopStart`).
- **QR-Компаньон для смартфона (локальный Wi-Fi)**:
  - Встроенный **Ktor CIO** HTTP/WebSocket сервер + QR-код прямо в «Настройках» ТВ.
  - Автономная мобильная веб-панель (без внешних CDN): **отправка сообщений в чат активного стрима ТВ со смартфона**, добавление стримеров по ссылке/нику, удалённый поиск и запуск стрима на ТВ, экспорт/импорт JSON-бэкапа и ввод токенов чата.
  - Защита локального API: 6-значный PIN с rate-limiting (`429` + авто-ротация), проверка `Host`/`Origin` (anti DNS-Rebinding), лимит тела `512 КБ` (`413`), шифрование токенов через системный **AndroidKeyStore (`AES/GCM/NoPadding`)** с исключением из Auto Backup.

## Архитектура модулей

| Модуль | Назначение |
|---|---|
| `:core:domain` | Чистый Kotlin JVM: доменные модели (`Platform`, `Channel`, `StreamInfo`, `ChatMessage`, `Emote`, `StreamHubBackup`) и интерфейсы провайдеров/репозиториев. |
| `:core:storage` | Room (`exportSchema = true`, миграции) для избранного + DataStore для настроек + `AndroidKeyStoreTokenCipher` для токенов. |
| `:core:network` | Единый `OkHttpClient` (`NetworkClientFactory`), `InMemoryCookieJar`, shared `Json`. |
| `:core:player` | Обёртка над `androidx.media3` (`StreamPlayerController`, `PlayerBufferConfig`, `TrackSelectionOverride`, Stats for Nerds). |
| `:core:emotes` | Резолвер 7TV v3 / BTTV v3 / FFZ v1 (`DefaultEmoteRegistry`), дисковый кэш, токенизатор zero-width. |
| `:core:chat-ui` | Compose-оверлей чата (`ChatOverlayPanel`, `ChatEmoteImageLoaders` с жёстким лимитом RAM/disk). |
| `:provider:vkvideo` | Провайдер VK Видео Live (REST v1 + Centrifugo WS). |
| `:provider:twitch` | Провайдер Twitch (GQL/Usher + анонимный IRCv3 WS). |
| `:provider:kick` | Провайдер Kick (публичный JSON API + Pusher WS). |
| `:feature:companion` | Ktor CIO HTTP/WS сервер, `PinGuard`, ZXing QR-матрица, JSON-бэкап, мобильная панель `assets/companion/index.html`. |
| `:app-tv` | Jetpack Compose for TV (`androidx.tv.material3`), D-Pad навигация, экран плеера и настроек. |

## Установка на телевизор / приставку

> 📖 **[Подробная инструкция по установке и настройке (Android TV, Яндекс ТВ / YaOS, Сбер Салют ТВ, QR-компаньон, «Звук в телефон», мультистрим, DNS)](docs/SETUP_GUIDE.md)**

1. Скачайте APK из **[GitHub Releases](https://github.com/Fi4Ka/StreamHubTV/releases/latest)** (или из [темы на 4PDA](https://4pda.to/forum/index.php?showtopic=1131455)).
2. Установите через флешку / *Send Files to TV* или по Wi-Fi через ADB:
   ```bash
   adb connect <IP_ТЕЛЕВИЗОРА>:5555
   adb install -r StreamHubTV-release.apk
   ```

## Локальная сборка и проверки (Verification Gate)

Требования: **JDK 17**, **Android SDK (API 35)**.

```bash
# Полный цикл проверок (0 GMS-зависимостей, Detekt, тесты, Lint, Debug и R8 Release APK)
./gradlew verifyNoGms detekt :core:domain:test testDebugUnitTest :app-tv:lintDebug :app-tv:assembleDebug :app-tv:assembleRelease
```

### Подпись релизного APK

По умолчанию `assembleRelease` использует debug-подпись для локальной проверки R8.  
Для боевой подписи задайте переменные окружения (или GitHub Secrets в `.github/workflows/release.yml`):

- `SIGNING_KEYSTORE_PATH` (в GitHub Secrets: `KEYSTORE_BASE64`)
- `SIGNING_STORE_PASSWORD` (в GitHub Secrets: `KEYSTORE_PASSWORD`)
- `SIGNING_KEY_ALIAS` (в GitHub Secrets: `KEY_ALIAS`)
- `SIGNING_KEY_PASSWORD` (в GitHub Secrets: `KEY_PASSWORD`)

Публикация релиза запускается автоматически при пуше тега `v*` (например, `git tag v0.4.0 && git push origin v0.4.0`).
