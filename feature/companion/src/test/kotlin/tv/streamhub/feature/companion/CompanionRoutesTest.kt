package tv.streamhub.feature.companion

import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.repository.AuthTokenRepository
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository

class CompanionRoutesTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `serves html on root without pin and enforces 6-digit pin on api and ws`() = testApplication {
        val harness = TestCompanionHarness(pin = "654321")
        application { harness.configure(this) }

        val htmlResponse = client.get("/")
        assertEquals(HttpStatusCode.OK, htmlResponse.status)
        assertTrue(htmlResponse.bodyAsText().contains("StreamHub Companion"))

        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/state").status)
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.get("/api/state") { header("X-Companion-Pin", "000000") }.status,
        )
        assertEquals(HttpStatusCode.Unauthorized, client.get("/ws?pin=000000").status)

        assertEquals(
            HttpStatusCode.OK,
            client.get("/api/state") { header("X-Companion-Pin", harness.pin) }.status,
        )
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.get("/api/state?pin=${harness.pin}").status,
        )
    }

    @Test
    fun `rate limits brute force after 5 wrong pins with 429 and rotates pin after 15 wrong attempts`() =
        testApplication {
            var nowMs = 1_000_000L
            val harness = TestCompanionHarness(
                pin = "582914",
                clockMs = { nowMs },
                onRegeneratePin = { pinHolder -> pinHolder.value = "917305" },
            )
            application { harness.configure(this) }

            // First 5 wrong attempts return 401 Unauthorized and arm the 30s lockout
            repeat(5) {
                val res = client.get("/api/state") { header("X-Companion-Pin", "111111") }
                assertEquals(HttpStatusCode.Unauthorized, res.status)
            }

            // 6th attempt (even with valid PIN!) during 30s lockout returns 429 + Retry-After: 30
            val lockedValidAttempt = client.get("/api/state") {
                header("X-Companion-Pin", "582914")
            }
            assertEquals(HttpStatusCode.TooManyRequests, lockedValidAttempt.status)
            assertEquals("30", lockedValidAttempt.headers[HttpHeaders.RetryAfter])

            // After 30s cooldown expires: 5 more wrong attempts (#6..#10) -> locked again
            nowMs += 30_001L
            repeat(5) {
                val res = client.get("/api/state") { header("X-Companion-Pin", "222222") }
                assertEquals(HttpStatusCode.Unauthorized, res.status)
            }
            assertEquals(
                HttpStatusCode.TooManyRequests,
                client.get("/api/state") { header("X-Companion-Pin", "222222") }.status,
            )

            // Wait another 30s and fail 4 more times (#12..#15, since one failed during lockout = #11):
            // at cumulative failure #15, PIN rotates automatically to 917305!
            nowMs += 30_001L
            repeat(3) {
                assertEquals(
                    HttpStatusCode.Unauthorized,
                    client.get("/api/state") { header("X-Companion-Pin", "333333") }.status,
                )
            }
            val fifteenthRes = client.get("/api/state") { header("X-Companion-Pin", "333333") }
            assertEquals(HttpStatusCode.TooManyRequests, fifteenthRes.status)
            assertEquals("917305", harness.pin)

            // Old PIN no longer works; rotated PIN immediately works for the legitimate TV owner
            assertEquals(
                HttpStatusCode.Unauthorized,
                client.get("/api/state") { header("X-Companion-Pin", "582914") }.status,
            )
            assertEquals(
                HttpStatusCode.OK,
                client.get("/api/state") { header("X-Companion-Pin", "917305") }.status,
            )
        }

    @Test
    fun `rejects untrusted Host and cross-origin mutating or ws requests with 403 Forbidden`() = testApplication {
        val harness = TestCompanionHarness(
            pin = "741852",
            allowedLanIp = "192.168.1.55",
            serverPort = 8765,
        )
        application { harness.configure(this) }

        // DNS rebinding Host header rejected on /api/* and /ws BEFORE PIN check
        val evilHostApi = client.get("/api/state") {
            header(HttpHeaders.Host, "rebind.attacker.example:8765")
            header("X-Companion-Pin", harness.pin)
        }
        assertEquals(HttpStatusCode.Forbidden, evilHostApi.status)

        val evilHostWs = client.get("/ws?pin=${harness.pin}") {
            header(HttpHeaders.Host, "evil.com")
        }
        assertEquals(HttpStatusCode.Forbidden, evilHostWs.status)

        // Trusted LAN Host + matching Origin succeeds on mutating POST
        val validLanPost = client.post("/api/remote/search") {
            header(HttpHeaders.Host, "192.168.1.55:8765")
            header(HttpHeaders.Origin, "http://192.168.1.55:8765")
            header("X-Companion-Pin", harness.pin)
            contentType(ContentType.Application.Json)
            setBody("""{"query":"cs2"}""")
        }
        assertEquals(HttpStatusCode.Accepted, validLanPost.status)

        // Malicious Origin on mutating POST / DELETE / WS returns 403 Forbidden
        val evilOriginPost = client.post("/api/favorites") {
            header(HttpHeaders.Host, "192.168.1.55:8765")
            header(HttpHeaders.Origin, "https://evil.example.com")
            header("X-Companion-Pin", harness.pin)
            contentType(ContentType.Application.Json)
            setBody("""{"input":"kuplinov"}""")
        }
        assertEquals(HttpStatusCode.Forbidden, evilOriginPost.status)

        val nullOriginDelete = client.delete("/api/tokens/TWITCH") {
            header(HttpHeaders.Host, "192.168.1.55:8765")
            header(HttpHeaders.Origin, "null")
            header("X-Companion-Pin", harness.pin)
        }
        assertEquals(HttpStatusCode.Forbidden, nullOriginDelete.status)

        val evilOriginWs = client.get("/ws?pin=${harness.pin}") {
            header(HttpHeaders.Host, "192.168.1.55:8765")
            header(HttpHeaders.Origin, "https://attacker.site")
        }
        assertEquals(HttpStatusCode.Forbidden, evilOriginWs.status)
    }

    @Test
    fun `enforces 512 KB request body limit with 413 Payload Too Large`() = testApplication {
        val harness = TestCompanionHarness()
        application { harness.configure(this) }

        val oversizedPayload = "a".repeat(512 * 1024 + 64)
        val backupRes = client.post("/api/backup") {
            header("X-Companion-Pin", harness.pin)
            contentType(ContentType.Application.Json)
            setBody(oversizedPayload)
        }
        assertEquals(HttpStatusCode.PayloadTooLarge, backupRes.status)

        val favoriteRes = client.post("/api/favorites") {
            header("X-Companion-Pin", harness.pin)
            contentType(ContentType.Application.Json)
            setBody("""{"input":"$oversizedPayload"}""")
        }
        assertEquals(HttpStatusCode.PayloadTooLarge, favoriteRes.status)
    }

    @Test
    fun `adds and deletes favorites and broadcasts websocket state updates`() = testApplication {
        val harness = TestCompanionHarness()
        application { harness.configure(this) }

        val wsClient = createClient { install(WebSockets) }
        wsClient.webSocket("/ws?pin=${harness.pin}") {
            harness.connectedClientsFlow.first { it == 1 }

            val addRes = client.post("/api/favorites") {
                header("X-Companion-Pin", harness.pin)
                contentType(ContentType.Application.Json)
                setBody("""{"input":"https://live.vkvideo.ru/Kuplinov","displayName":"Куплинов"}""")
            }
            assertEquals(HttpStatusCode.OK, addRes.status)
            val savedObj = json.parseToJsonElement(addRes.bodyAsText()).jsonObject
            assertEquals("VK_VIDEO", savedObj.getValue("platform").jsonPrimitive.content)
            assertEquals("kuplinov", savedObj.getValue("slug").jsonPrimitive.content)
            assertEquals("Куплинов", savedObj.getValue("displayName").jsonPrimitive.content)

            val wsFrame = incoming.receive() as Frame.Text
            assertEquals("""{"type":"state_updated"}""", wsFrame.readText())
        }
        harness.connectedClientsFlow.first { it == 0 }

        val invalidRes = client.post("/api/favorites") {
            header("X-Companion-Pin", harness.pin)
            contentType(ContentType.Application.Json)
            setBody("""{"input":"https://youtube.com/watch?v=1"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, invalidRes.status)

        val delRes = client.delete("/api/favorites/VK_VIDEO/kuplinov") {
            header("X-Companion-Pin", harness.pin)
        }
        assertEquals(HttpStatusCode.NoContent, delRes.status)
        assertTrue(harness.favoritesRepo.observeFavorites().first().isEmpty())
    }

    @Test
    fun `saves masks and clears auth tokens without ever exposing raw secret`() = testApplication {
        val harness = TestCompanionHarness()
        application { harness.configure(this) }

        val secretToken = "super-secret-oauth-token-999"
        val saveRes = client.post("/api/tokens") {
            header("X-Companion-Pin", harness.pin)
            contentType(ContentType.Application.Json)
            setBody("""{"platform":"TWITCH","token":"$secretToken","username":"tv_viewer"}""")
        }
        assertEquals(HttpStatusCode.OK, saveRes.status)
        assertFalse(saveRes.bodyAsText().contains(secretToken))

        val stateRes = client.get("/api/state") { header("X-Companion-Pin", harness.pin) }
        val stateBody = stateRes.bodyAsText()
        assertFalse("State JSON must never expose raw token", stateBody.contains(secretToken))
        val tokensObj = json.parseToJsonElement(stateBody).jsonObject.getValue("tokens").jsonObject
        val twitchStatus = tokensObj.getValue("TWITCH").jsonObject
        assertTrue(twitchStatus.getValue("configured").jsonPrimitive.boolean)
        assertEquals("tv_viewer", twitchStatus.getValue("username").jsonPrimitive.content)

        val backupRes = client.get("/api/backup") { header("X-Companion-Pin", harness.pin) }
        assertEquals(HttpStatusCode.OK, backupRes.status)
        assertTrue(
            backupRes.headers[HttpHeaders.ContentDisposition].orEmpty()
                .contains("streamhub-backup.json"),
        )
        assertFalse("Backup JSON must never expose raw token", backupRes.bodyAsText().contains(secretToken))

        val clearRes = client.delete("/api/tokens/TWITCH") {
            header("X-Companion-Pin", harness.pin)
        }
        assertEquals(HttpStatusCode.NoContent, clearRes.status)
        val afterClear = client.get("/api/state") { header("X-Companion-Pin", harness.pin) }.bodyAsText()
        val clearedStatus = json.parseToJsonElement(afterClear)
            .jsonObject.getValue("tokens").jsonObject.getValue("TWITCH").jsonObject
        assertFalse(clearedStatus.getValue("configured").jsonPrimitive.boolean)
    }

    @Test
    fun `imports backup atomically via batch addFavorites and updateSettings while filtering invalid slugs`() =
        testApplication {
            val rawBackupWithValidAndInvalid = """
                {
                  "version": 1,
                  "exportedAtEpochMs": 1700000000000,
                  "favorites": [
                    {
                      "platform": "KICK",
                      "channelId": "xQc",
                      "slug": "xQc",
                      "displayName": "xQc",
                      "addedAtEpochMs": 100,
                      "externalUserId": "98765"
                    },
                    {
                      "platform": "TWITCH",
                      "channelId": "",
                      "slug": "   ",
                      "displayName": "BlankBroken"
                    },
                    {
                      "platform": "VK_VIDEO",
                      "channelId": "bad slug spaces",
                      "slug": "bad slug spaces",
                      "displayName": "Malformed"
                    }
                  ],
                  "settings": {
                    "emotePerformanceMode": "STATIC",
                    "bufferProfile": "LOW_RAM_1_5GB",
                    "chatDisplayMode": "SIDEBAR",
                    "chatOverlayEnabled": true,
                    "chatOverlayOpacity": 0.85,
                    "chatFontScale": 1.15,
                    "showStatsForNerds": true
                  }
                }
            """.trimIndent()

            val targetHarness = TestCompanionHarness()
            application { targetHarness.configure(this) }

            val importRes = client.post("/api/backup") {
                header("X-Companion-Pin", targetHarness.pin)
                contentType(ContentType.Application.Json)
                setBody(rawBackupWithValidAndInvalid)
            }
            assertEquals(HttpStatusCode.OK, importRes.status)
            val importedCount = json.parseToJsonElement(importRes.bodyAsText())
                .jsonObject.getValue("importedFavorites").jsonPrimitive.int
            assertEquals(1, importedCount)

            // Verify single atomic batch upsert & single settings transaction
            assertEquals(0, targetHarness.favoritesRepo.singleAddCalls)
            assertEquals(1, targetHarness.favoritesRepo.batchAddCalls)
            assertEquals(1, targetHarness.settingsRepo.updateSettingsCalls)

            val stateRes = client.get("/api/state") { header("X-Companion-Pin", targetHarness.pin) }
            val stateObj = json.parseToJsonElement(stateRes.bodyAsText()).jsonObject
            val favoritesArr = stateObj.getValue("favorites").jsonArray
            assertEquals(1, favoritesArr.size)
            assertEquals("xqc", favoritesArr[0].jsonObject.getValue("slug").jsonPrimitive.content)
            assertEquals("98765", favoritesArr[0].jsonObject.getValue("externalUserId").jsonPrimitive.content)

            val settingsObj = stateObj.getValue("settings").jsonObject
            assertEquals("STATIC", settingsObj.getValue("emotePerformanceMode").jsonPrimitive.content)
            assertEquals("LOW_RAM_1_5GB", settingsObj.getValue("bufferProfile").jsonPrimitive.content)
        }

    @Test
    fun `emits remote search and open channel commands`() = testApplication {
        val harness = TestCompanionHarness()
        application { harness.configure(this) }

        val searchRes = client.post("/api/remote/search") {
            header("X-Companion-Pin", harness.pin)
            contentType(ContentType.Application.Json)
            setBody("""{"query":"  dota 2  "}""")
        }
        assertEquals(HttpStatusCode.Accepted, searchRes.status)

        val openRes = client.post("/api/remote/open") {
            header("X-Companion-Pin", harness.pin)
            contentType(ContentType.Application.Json)
            setBody("""{"platform":"VK_VIDEO","slug":"kuplinov","displayName":"Kuplinov"}""")
        }
        assertEquals(HttpStatusCode.Accepted, openRes.status)

        assertEquals(
            listOf(
                CompanionRemoteCommand.RunSearch("dota 2"),
                CompanionRemoteCommand.OpenChannel(Platform.VK_VIDEO, "kuplinov", "Kuplinov"),
            ),
            harness.emittedCommands,
        )
    }

    @Test
    fun `exposes activeChannel in state and enforces pin validation token and upstream mapping on chat send`() =
        testApplication {
            val harness = TestCompanionHarness(
                allowedLanIp = "192.168.1.55",
                serverPort = 8765,
            )
            application { harness.configure(this) }

            // 1. Without PIN -> 401; untrusted Origin -> 403
            assertEquals(
                HttpStatusCode.Unauthorized,
                client.post("/api/chat/send") {
                    contentType(ContentType.Application.Json)
                    setBody("""{"text":"hello"}""")
                }.status,
            )
            assertEquals(
                HttpStatusCode.Forbidden,
                client.post("/api/chat/send") {
                    header(HttpHeaders.Host, "192.168.1.55:8765")
                    header(HttpHeaders.Origin, "https://evil.example")
                    header("X-Companion-Pin", harness.pin)
                    contentType(ContentType.Application.Json)
                    setBody("""{"text":"hello"}""")
                }.status,
            )

            // 2. GET /api/state has activeChannel == null when no stream is open, and chat/send returns 409
            val initialStateObj = json.parseToJsonElement(
                client.get("/api/state") { header("X-Companion-Pin", harness.pin) }.bodyAsText(),
            ).jsonObject
            assertEquals(JsonNull, initialStateObj["activeChannel"])

            val noStreamRes = client.post("/api/chat/send") {
                header("X-Companion-Pin", harness.pin)
                contentType(ContentType.Application.Json)
                setBody("""{"text":"Привет чат!"}""")
            }
            assertEquals(HttpStatusCode.Conflict, noStreamRes.status)
            assertEquals(
                "Откройте стрим на ТВ, чтобы писать в чат",
                json.parseToJsonElement(noStreamRes.bodyAsText()).jsonObject.getValue("error").jsonPrimitive.content,
            )

            // 3. Activate Twitch channel on TV -> GET /api/state exposes activeChannel
            val activeChannel = Channel(
                id = "bratishkinoff",
                platform = Platform.TWITCH,
                slug = "bratishkinoff",
                displayName = "Bratishkinoff",
            )
            harness.activeChannel = CompanionActiveChannel(
                channel = activeChannel,
                title = "Вечерний стрим",
            )

            val activeStateObj = json.parseToJsonElement(
                client.get("/api/state") { header("X-Companion-Pin", harness.pin) }.bodyAsText(),
            ).jsonObject.getValue("activeChannel").jsonObject
            assertEquals("TWITCH", activeStateObj.getValue("platform").jsonPrimitive.content)
            assertEquals("bratishkinoff", activeStateObj.getValue("slug").jsonPrimitive.content)
            assertEquals("Bratishkinoff", activeStateObj.getValue("displayName").jsonPrimitive.content)
            assertEquals("Вечерний стрим", activeStateObj.getValue("title").jsonPrimitive.content)

            // 4. Blank text and >500 chars -> 400 Bad Request
            assertEquals(
                HttpStatusCode.BadRequest,
                client.post("/api/chat/send") {
                    header("X-Companion-Pin", harness.pin)
                    contentType(ContentType.Application.Json)
                    setBody("""{"text":"   "}""")
                }.status,
            )
            assertEquals(
                HttpStatusCode.BadRequest,
                client.post("/api/chat/send") {
                    header("X-Companion-Pin", harness.pin)
                    contentType(ContentType.Application.Json)
                    setBody("""{"text":"${"a".repeat(501)}"}""")
                }.status,
            )

            // 5. Missing token -> 400 Bad Request with clear prompt
            val missingTokenRes = client.post("/api/chat/send") {
                header("X-Companion-Pin", harness.pin)
                contentType(ContentType.Application.Json)
                setBody("""{"text":"Kappa"}""")
            }
            assertEquals(HttpStatusCode.BadRequest, missingTokenRes.status)
            assertTrue(
                json.parseToJsonElement(missingTokenRes.bodyAsText())
                    .jsonObject.getValue("error").jsonPrimitive.content.contains("Токены"),
            )

            // 6. Save token -> 200 {"sent": true} + event toast on TV
            harness.tokenRepo.saveToken(
                PlatformAuthToken(
                    platform = Platform.TWITCH,
                    token = "oauth:secret_ttv",
                    username = "tv_fan",
                ),
            )
            var capturedText = ""
            harness.chatSender = { ch, msg, tok ->
                assertEquals(activeChannel, ch)
                assertEquals("oauth:secret_ttv", tok.token)
                capturedText = msg
                Result.success(Unit)
            }

            val okRes = client.post("/api/chat/send") {
                header("X-Companion-Pin", harness.pin)
                contentType(ContentType.Application.Json)
                setBody("""{"text":"  PogChamp в чате!  "}""")
            }
            assertEquals(HttpStatusCode.OK, okRes.status)
            assertTrue(json.parseToJsonElement(okRes.bodyAsText()).jsonObject.getValue("sent").jsonPrimitive.boolean)
            assertEquals("PogChamp в чате!", capturedText)
            assertEquals("Отправлено сообщение в чат", harness.lastEventMessage)

            // 7. Upstream failure -> 502 Bad Gateway
            harness.chatSender = { _, _, _ ->
                Result.failure(java.io.IOException("Twitch IRC недоступен"))
            }
            val upstreamErrRes = client.post("/api/chat/send") {
                header("X-Companion-Pin", harness.pin)
                contentType(ContentType.Application.Json)
                setBody("""{"text":"Ещё раз"}""")
            }
            assertEquals(HttpStatusCode.BadGateway, upstreamErrRes.status)
            assertEquals(
                "Twitch IRC недоступен",
                json.parseToJsonElement(upstreamErrRes.bodyAsText())
                    .jsonObject.getValue("error").jsonPrimitive.content,
            )
        }

    @Test
    fun `controller setActiveChannel broadcasts state_updated over live websocket and routes chat sender`() =
        kotlinx.coroutines.runBlocking {
            val port = ServerSocket(0).use { it.localPort }
            val harness = TestCompanionHarness()
            val controller = CompanionServerController(
                favoritesRepository = harness.favoritesRepo,
                settingsRepository = harness.settingsRepo,
                authTokenRepository = harness.tokenRepo,
                loadWebAssetHtml = { "<html></html>" },
                resolveLocalIpAddress = { "192.168.1.55" },
                port = port,
            )
            var sentPayload = ""
            controller.setChatSender { channel, text, _ ->
                sentPayload = "${channel.slug}:$text"
                Result.success(Unit)
            }
            try {
                controller.start()
                val pin = controller.state.value.sessionPin
                harness.tokenRepo.saveToken(PlatformAuthToken(Platform.KICK, "kick_tok"))
                controller.setActiveChannel(
                    CompanionActiveChannel(
                        channel = Channel(id = "xqc", platform = Platform.KICK, slug = "xqc", displayName = "xQc"),
                        title = "Kick Live",
                    ),
                )

                val stateConn =
                    (URL("http://127.0.0.1:$port/api/state").openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        setRequestProperty("X-Companion-Pin", pin)
                    }
                assertEquals(200, stateConn.responseCode)
                val stateJson = stateConn.inputStream.bufferedReader().use { it.readText() }
                stateConn.disconnect()
                val activeObj = json.parseToJsonElement(stateJson).jsonObject.getValue("activeChannel").jsonObject
                assertEquals("KICK", activeObj.getValue("platform").jsonPrimitive.content)
                assertEquals("xqc", activeObj.getValue("slug").jsonPrimitive.content)

                val conn =
                    (URL("http://127.0.0.1:$port/api/chat/send").openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        doOutput = true
                        setRequestProperty("X-Companion-Pin", pin)
                        setRequestProperty("Content-Type", "application/json")
                    }
                conn.outputStream.use { it.write("""{"text":"Hello from phone"}""".toByteArray(Charsets.UTF_8)) }
                assertEquals(200, conn.responseCode)
                conn.disconnect()

                assertEquals("xqc:Hello from phone", sentPayload)
                assertEquals("Отправлено сообщение в чат", controller.state.value.lastEventMessage)
            } finally {
                controller.stop()
            }
        }

    @Test
    fun `controller refuses loopback fallback when LAN is offline`() = kotlinx.coroutines.runBlocking {
        val harness = TestCompanionHarness()
        val offlineController = CompanionServerController(
            favoritesRepository = harness.favoritesRepo,
            settingsRepository = harness.settingsRepo,
            authTokenRepository = harness.tokenRepo,
            loadWebAssetHtml = { "<html></html>" },
            resolveLocalIpAddress = { null },
            port = 0,
        )

        offlineController.start()
        val state = offlineController.state.value
        assertFalse(state.isRunning)
        assertNull(state.localUrl)
        assertNull(state.qrMatrix)
        assertEquals("Не найдено подключение к Wi-Fi / LAN", state.errorMessage)
    }

    @Test
    fun `controller starts with 6-digit pin, rotates qr after 15 bad pins, and captures port conflict`() =
        kotlinx.coroutines.runBlocking {
            val port = ServerSocket(0).use { it.localPort }
            val clockNow = 50_000L
            val harness = TestCompanionHarness()
            val controller = CompanionServerController(
                favoritesRepository = harness.favoritesRepo,
                settingsRepository = harness.settingsRepo,
                authTokenRepository = harness.tokenRepo,
                loadWebAssetHtml = { "<html></html>" },
                resolveLocalIpAddress = { "192.168.1.55" },
                port = port,
                clockMs = { clockNow },
            )
            try {
                controller.start()
                val runningState = controller.state.value
                assertTrue(runningState.isRunning)
                assertEquals("http://192.168.1.55:$port", runningState.localUrl)
                assertEquals(6, runningState.sessionPin.length)
                assertTrue(runningState.sessionPin.all(Char::isDigit))
                val initialQr = runningState.qrMatrix
                assertNotNull(initialQr)

                // Idempotent second call keeps same session PIN
                controller.start()
                assertEquals(runningState.sessionPin, controller.state.value.sessionPin)

                // Port conflict on another controller instance is caught into errorMessage without TOCTOU probe
                val conflicting = CompanionServerController(
                    favoritesRepository = harness.favoritesRepo,
                    settingsRepository = harness.settingsRepo,
                    authTokenRepository = harness.tokenRepo,
                    loadWebAssetHtml = { "<html></html>" },
                    resolveLocalIpAddress = { "192.168.1.55" },
                    port = port,
                )
                conflicting.start()
                assertFalse(conflicting.state.value.isRunning)
                assertNotNull(conflicting.state.value.errorMessage)

                // Trigger 15 wrong PIN attempts against live server -> PIN and QR matrix must regenerate
                repeat(15) {
                    val conn =
                        (URL("http://127.0.0.1:$port/api/state").openConnection() as HttpURLConnection).apply {
                            requestMethod = "GET"
                            setRequestProperty("X-Companion-Pin", "000000")
                        }
                    conn.responseCode
                    conn.disconnect()
                }

                val rotatedState = controller.state.value
                assertEquals(6, rotatedState.sessionPin.length)
                assertNotEquals(runningState.sessionPin, rotatedState.sessionPin)
                assertNotEquals(initialQr, rotatedState.qrMatrix)
            } finally {
                controller.stop()
                assertFalse(controller.state.value.isRunning)
            }
        }

    @Test
    fun `controller stopAsync with delay respects cancelPendingStop and active privateListening`() =
        kotlinx.coroutines.runBlocking {
            val port = ServerSocket(0).use { it.localPort }
            val harness = TestCompanionHarness()
            val controller = CompanionServerController(
                favoritesRepository = harness.favoritesRepo,
                settingsRepository = harness.settingsRepo,
                authTokenRepository = harness.tokenRepo,
                loadWebAssetHtml = { "<html></html>" },
                resolveLocalIpAddress = { "192.168.1.55" },
                port = port,
            )
            try {
                controller.start()
                assertTrue(controller.state.value.isRunning)

                // 1. cancelPendingStop aborts scheduled stop
                controller.stopAsync(delayMs = 120L)
                controller.cancelPendingStop()
                kotlinx.coroutines.delay(180L)
                assertTrue(controller.state.value.isRunning)

                // 2. Active privateListening prevents delayed stop
                controller.setActiveChannel(
                    CompanionActiveChannel(
                        channel = Channel(id = "shroud", platform = Platform.TWITCH, slug = "shroud", displayName = "shroud"),
                        title = "Live",
                    ),
                )
                controller.setActivePlaybackSource(
                    tv.streamhub.core.domain.model.PlaybackSource(
                        url = "https://usher.ttvnw.net/api/channel/hls/shroud.m3u8",
                        protocol = tv.streamhub.core.domain.model.StreamProtocol.HLS,
                        qualityLabel = "Auto",
                    ),
                )
                assertTrue(controller.togglePrivateListening())
                controller.stopAsync(delayMs = 80L)
                kotlinx.coroutines.delay(150L)
                assertTrue(controller.state.value.isRunning)

                // 3. Turn off privateListening -> delayed stop shuts down server when idle
                assertFalse(controller.togglePrivateListening())
                controller.stopAsync(delayMs = 60L)
                kotlinx.coroutines.delay(150L)
                assertFalse(controller.state.value.isRunning)
            } finally {
                controller.stop()
            }
        }

    @Test
    fun `relay settings support scope and enabled toggle, test route validates EXTM3U and SSRF, and backup preserves relay`() =
        testApplication {
            var relayResponseCode = 200
            var relayResponseBody = "#EXTM3U\n#EXT-X-VERSION:3\nhttps://cdn.example/seg1.ts\n"
            var capturedProbeAuthHeader: String? = null
            val mockHttp = okhttp3.OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    capturedProbeAuthHeader = req.header("Authorization")
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(relayResponseCode)
                        .message("Mock")
                        .body(
                            okhttp3.ResponseBody.Companion.run {
                                relayResponseBody.toByteArray(Charsets.UTF_8).toResponseBody(null)
                            },
                        )
                        .build()
                }
                .build()
            val harness = TestCompanionHarness(
                allowedLanIp = "192.168.1.55",
                serverPort = 8765,
                httpClient = mockHttp,
            )
            application { harness.configure(this) }

            // 1. Save Relay URL with scope = ALL_PLATFORMS and enabled = false (URL preserved!)
            val saveRes = client.post("/api/settings/relay") {
                header("X-Companion-Pin", harness.pin)
                contentType(ContentType.Application.Json)
                setBody(
                    """{"relayUrl":"https://relay.example.com/hls/{channel}.m3u8","scope":"ALL_PLATFORMS","enabled":false}""",
                )
            }
            assertEquals(HttpStatusCode.OK, saveRes.status)
            val savedSettings = harness.settingsRepo.observeSettings().first()
            assertEquals("https://relay.example.com/hls/{channel}.m3u8", savedSettings.customHlsRelayUrl)
            assertEquals(tv.streamhub.core.domain.model.HlsRelayScope.ALL_PLATFORMS, savedSettings.customHlsRelayScope)
            assertFalse(savedSettings.customHlsRelayEnabled)

            // 2. Backup import preserves local customHlsRelayUrl, customHlsRelayScope, and customHlsRelayEnabled
            val imported = CompanionBackupCodec.importJson(
                rawJson = """
                    {
                      "version": 1,
                      "exportedAtEpochMs": 1000,
                      "favorites": [],
                      "settings": {
                        "customHlsRelayUrl": "https://other-device.example/{channel}.m3u8",
                        "customHlsRelayScope": "TWITCH_ONLY",
                        "customHlsRelayEnabled": true
                      }
                    }
                """.trimIndent(),
                favoritesRepository = harness.favoritesRepo,
                settingsRepository = harness.settingsRepo,
            )
            assertEquals("https://relay.example.com/hls/{channel}.m3u8", imported.settings.customHlsRelayUrl)
            assertEquals(tv.streamhub.core.domain.model.HlsRelayScope.ALL_PLATFORMS, imported.settings.customHlsRelayScope)
            assertFalse(imported.settings.customHlsRelayEnabled)

            // 3. POST /api/settings/relay/test rejects SSRF loopback & self companion port
            for (forbiddenUrl in listOf(
                "http://127.0.0.1:8080/hls/{channel}.m3u8",
                "https://localhost/hls/{channel}.m3u8",
                "http://192.168.1.55:8765/api/state",
            )) {
                val ssrfRes = client.post("/api/settings/relay/test") {
                    header("X-Companion-Pin", harness.pin)
                    contentType(ContentType.Application.Json)
                    setBody("""{"relayUrl":"$forbiddenUrl"}""")
                }
                assertEquals(HttpStatusCode.BadRequest, ssrfRes.status)
                val obj = json.parseToJsonElement(ssrfRes.bodyAsText()).jsonObject
                assertFalse(obj.getValue("ok").jsonPrimitive.boolean)
            }

            // 4. Valid relay returning 200 + #EXTM3U -> ok = true, zero auth tokens sent
            harness.tokenRepo.saveToken(PlatformAuthToken(Platform.TWITCH, "secret_oauth_token"))
            val okTestRes = client.post("/api/settings/relay/test") {
                header("X-Companion-Pin", harness.pin)
                contentType(ContentType.Application.Json)
                setBody("""{"relayUrl":"https://relay.example.com/hls/{channel}.m3u8","testChannel":"shroud"}""")
            }
            assertEquals(HttpStatusCode.OK, okTestRes.status)
            val okTestObj = json.parseToJsonElement(okTestRes.bodyAsText()).jsonObject
            assertTrue(okTestObj.getValue("ok").jsonPrimitive.boolean)
            assertEquals(200, okTestObj.getValue("statusCode").jsonPrimitive.int)
            assertNull(capturedProbeAuthHeader)

            // 5. HTTP 200 without #EXTM3U -> ok = false
            relayResponseBody = "<html>Not a playlist</html>"
            val htmlTestRes = client.post("/api/settings/relay/test") {
                header("X-Companion-Pin", harness.pin)
                contentType(ContentType.Application.Json)
                setBody("""{"relayUrl":"https://relay.example.com/hls/{channel}.m3u8"}""")
            }
            assertEquals(HttpStatusCode.OK, htmlTestRes.status)
            val htmlObj = json.parseToJsonElement(htmlTestRes.bodyAsText()).jsonObject
            assertFalse(htmlObj.getValue("ok").jsonPrimitive.boolean)
            assertEquals(200, htmlObj.getValue("statusCode").jsonPrimitive.int)
        }

    @Test
    fun `PinGuard isolates lockout per client IP and backup import preserves local DoH and tunneling`() =
        kotlinx.coroutines.test.runTest {
            val guard = PinGuard(sessionPinProvider = { "123456" }, clockMs = { 10_000L })
            repeat(PinGuard.LOCKOUT_THRESHOLD) {
                assertEquals(PinGuard.Decision.Unauthorized, guard.verify("000000", clientKey = "192.168.1.99"))
            }
            assertTrue(guard.verify("123456", clientKey = "192.168.1.99") is PinGuard.Decision.RateLimited)
            assertEquals(PinGuard.Decision.Allowed, guard.verify("123456", clientKey = "192.168.1.42"))

            val favRepo = FakeFavoritesRepository()
            val settingsRepo = FakeSettingsRepository()
            settingsRepo.updateSettings {
                it.copy(
                    dnsOverHttpsMode = tv.streamhub.core.domain.model.DnsOverHttpsMode.CLOUDFLARE,
                    tunneledPlaybackEnabled = true,
                )
            }
            val rawBackup = """
                {
                  "version": 1,
                  "exportedAtEpochMs": 1000,
                  "favorites": [],
                  "settings": {
                    "chatOverlayOpacity": 0.55,
                    "dnsOverHttpsMode": "SYSTEM",
                    "tunneledPlaybackEnabled": false
                  }
                }
            """.trimIndent()
            val imported = CompanionBackupCodec.importJson(rawBackup, favRepo, settingsRepo)
            assertEquals(0.55f, imported.settings.chatOverlayOpacity, 0.001f)
            assertEquals(
                tv.streamhub.core.domain.model.DnsOverHttpsMode.CLOUDFLARE,
                settingsRepo.observeSettings().first().dnsOverHttpsMode,
            )
            assertTrue(settingsRepo.observeSettings().first().tunneledPlaybackEnabled)
        }

    @Test
    fun `passport export and import roundtrips via HTTP API and accepts v1 remote actions`() = testApplication {
        val harness = TestCompanionHarness()
        harness.favoritesRepo.addFavorite(
            FavoriteChannel(Platform.TWITCH, "shroud", "shroud", "shroud"),
        )
        harness.favoritesRepo.addFavorite(
            FavoriteChannel(Platform.VK_VIDEO, "c_a_k_e", "c_a_k_e", "CAKE"),
        )
        harness.settingsRepo.updateSettings {
            it.copy(
                bufferProfile = PlayerBufferProfile.LOW_LATENCY,
                chatDisplayMode = ChatDisplayMode.SIDEBAR,
                dnsOverHttpsMode = tv.streamhub.core.domain.model.DnsOverHttpsMode.GOOGLE,
            )
        }
        application { harness.configure(this) }

        val exportRes = client.get("/api/passport") {
            header("X-Companion-Pin", harness.pin)
        }
        assertEquals(HttpStatusCode.OK, exportRes.status)
        val exportObj = json.parseToJsonElement(exportRes.bodyAsText()).jsonObject
        val passport = exportObj.getValue("passport").jsonPrimitive.content
        assertTrue(passport.startsWith("SHP1:"))
        assertEquals(2, exportObj.getValue("favoritesCount").jsonPrimitive.int)

        // Wipe favorites and switch settings, then re-import passport
        harness.favoritesRepo.removeFavorite(Platform.TWITCH, "shroud")
        harness.favoritesRepo.removeFavorite(Platform.VK_VIDEO, "c_a_k_e")
        harness.settingsRepo.updateSettings {
            it.copy(
                bufferProfile = PlayerBufferProfile.LOW_RAM_1_5GB,
                dnsOverHttpsMode = tv.streamhub.core.domain.model.DnsOverHttpsMode.CLOUDFLARE,
            )
        }

        val importRes = client.post("/api/passport") {
            header("X-Companion-Pin", harness.pin)
            contentType(ContentType.Application.Json)
            setBody("""{"passport":"$passport"}""")
        }
        assertEquals(HttpStatusCode.OK, importRes.status)
        assertEquals(2, harness.favoritesRepo.observeFavorites().first().size)
        val restoredSettings = harness.settingsRepo.observeSettings().first()
        assertEquals(PlayerBufferProfile.LOW_LATENCY, restoredSettings.bufferProfile)
        // Device-local DoH mode must be preserved!
        assertEquals(
            tv.streamhub.core.domain.model.DnsOverHttpsMode.CLOUDFLARE,
            restoredSettings.dnsOverHttpsMode,
        )

        // Verify v1.0.0 remote control actions
        for (actionName in listOf("LAST_CHANNEL", "REWIND_30S", "PHONE_OFFLOAD_TOGGLE")) {
            val ctrlRes = client.post("/api/remote/control") {
                header("X-Companion-Pin", harness.pin)
                contentType(ContentType.Application.Json)
                setBody("""{"action":"$actionName"}""")
            }
            assertEquals(HttpStatusCode.Accepted, ctrlRes.status)
        }
        assertEquals(
            listOf(
                CompanionPlayerAction.LAST_CHANNEL,
                CompanionPlayerAction.REWIND_30S,
                CompanionPlayerAction.PHONE_OFFLOAD_TOGGLE,
            ),
            harness.emittedCommands
                .filterIsInstance<CompanionRemoteCommand.PlayerControl>()
                .map { it.action },
        )
    }
}

private class TestCompanionHarness(
    pin: String = "432198",
    private val allowedLanIp: String? = null,
    private val serverPort: Int = CompanionServerState.DEFAULT_PORT,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val onRegeneratePin: (MutableStateFlow<String>) -> Unit = {},
    private val httpClient: okhttp3.OkHttpClient = tv.streamhub.core.network.NetworkClientFactory.createOkHttpClient(),
) {
    private val pinFlow = MutableStateFlow(pin)
    val pin: String
        get() = pinFlow.value

    val favoritesRepo = FakeFavoritesRepository()
    val settingsRepo = FakeSettingsRepository()
    val tokenRepo = FakeAuthTokenRepository()
    val emittedCommands = mutableListOf<CompanionRemoteCommand>()
    var activeChannel: CompanionActiveChannel? = null
    var lastEventMessage: String? = null
    var chatSender: suspend (Channel, String, PlatformAuthToken) -> Result<Unit> = { _, _, _ ->
        Result.success(Unit)
    }

    val connectedClientsFlow = MutableStateFlow(0)
    val wsHub = CompanionWsHub { connectedClientsFlow.value = it }

    fun configure(app: io.ktor.server.application.Application) {
        val guard = PinGuard(
            sessionPinProvider = { pinFlow.value },
            clockMs = clockMs,
            onRegeneratePin = { onRegeneratePin(pinFlow) },
        )
        app.attributes.put(CompanionWsHubAttrKey, wsHub)
        app.configureCompanionRouting(
            favoritesRepository = favoritesRepo,
            settingsRepository = settingsRepo,
            authTokenRepository = tokenRepo,
            sessionPinProvider = { pinFlow.value },
            loadWebAssetHtml = { "<!doctype html><title>StreamHub Companion</title>" },
            onRemoteCommand = { emittedCommands.add(it) },
            onClientsCountChanged = { connectedClientsFlow.value = it },
            onEventMessage = { lastEventMessage = it },
            pinGuard = guard,
            allowedLanIpProvider = { allowedLanIp },
            serverPort = serverPort,
            activeChannelProvider = { activeChannel },
            onSendChatMessage = { ch, msg, tok -> chatSender(ch, msg, tok) },
            httpClient = httpClient,
        )
    }
}

private class FakeFavoritesRepository : FavoritesRepository {
    private val items = MutableStateFlow<List<FavoriteChannel>>(emptyList())
    var singleAddCalls: Int = 0
        private set
    var batchAddCalls: Int = 0
        private set

    override fun observeFavorites(): Flow<List<FavoriteChannel>> = items

    override suspend fun addFavorite(channel: FavoriteChannel) {
        singleAddCalls += 1
        items.update { current ->
            current.filterNot { it.compositeKey == channel.compositeKey } + channel
        }
    }

    override suspend fun addFavorites(channels: List<FavoriteChannel>) {
        batchAddCalls += 1
        items.update { current ->
            val incomingKeys = channels.map { it.compositeKey }.toSet()
            current.filterNot { it.compositeKey in incomingKeys } + channels
        }
    }

    override suspend fun removeFavorite(platform: Platform, channelId: String) {
        val key = "${platform.name}:${channelId.trim().lowercase()}"
        items.update { current -> current.filterNot { it.compositeKey == key } }
    }

    override suspend fun isFavorite(platform: Platform, channelId: String): Boolean {
        val key = "${platform.name}:${channelId.trim().lowercase()}"
        return items.value.any { it.compositeKey == key }
    }
}

private class FakeSettingsRepository : SettingsRepository {
    private val state = MutableStateFlow(AppSettings())
    var updateSettingsCalls: Int = 0
        private set

    override fun observeSettings(): Flow<AppSettings> = state

    override suspend fun setEmotePerformanceMode(mode: EmotePerformanceMode) {
        state.update { it.copy(emotePerformanceMode = mode) }
    }

    override suspend fun setBufferProfile(profile: PlayerBufferProfile) {
        state.update { it.copy(bufferProfile = profile) }
    }

    override suspend fun setChatOverlayEnabled(enabled: Boolean) {
        state.update { it.copy(chatOverlayEnabled = enabled) }
    }

    override suspend fun setChatDisplayMode(mode: ChatDisplayMode) {
        state.update { it.copy(chatDisplayMode = mode, chatOverlayEnabled = mode != ChatDisplayMode.HIDDEN) }
    }

    override suspend fun setChatOverlayOpacity(opacity: Float) {
        state.update { it.copy(chatOverlayOpacity = opacity) }
    }

    override suspend fun setChatFontScale(scale: Float) {
        state.update { it.copy(chatFontScale = scale) }
    }

    override suspend fun setShowStatsForNerds(enabled: Boolean) {
        state.update { it.copy(showStatsForNerds = enabled) }
    }

    override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        updateSettingsCalls += 1
        state.value = transform(state.value)
    }
}

private class FakeAuthTokenRepository : AuthTokenRepository {
    private val tokens = MutableStateFlow<Map<Platform, PlatformAuthToken>>(emptyMap())

    override fun observeTokens(): Flow<Map<Platform, PlatformAuthToken>> = tokens

    override suspend fun saveToken(token: PlatformAuthToken) {
        tokens.update { it + (token.platform to token) }
    }

    override suspend fun clearToken(platform: Platform) {
        tokens.update { it - platform }
    }
}
