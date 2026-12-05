package tv.streamhub.feature.companion

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlinx.coroutines.flow.first
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository

data class DecodedPassport(
    val favorites: List<FavoriteChannel>,
    val bufferProfile: PlayerBufferProfile,
    val emotePerformanceMode: EmotePerformanceMode,
    val chatDisplayMode: ChatDisplayMode,
)

/**
 * Offline Zero-Account QR Passport codec (`SHP1:<base64url(deflate)>`, API 23+ pure Kotlin/JDK).
 * Packs up to 40 favorite channels and core preferences into a compact scannable offline QR string.
 */
object CompactPassportCodec {
    private const val PREFIX = "SHP1:"
    private const val MAX_PASSPORT_FAVORITES = 40
    private const val MAX_ENCODED_CHARS = 4_096
    private const val MAX_DECOMPRESSED_BYTES = 16 * 1024
    private const val MAX_DISPLAY_NAME_CHARS = 40

    fun encode(
        favorites: List<FavoriteChannel>,
        settings: AppSettings,
    ): String {
        val sb = StringBuilder()
        sb.append("v1|")
            .append(settings.bufferProfile.ordinal)
            .append('|')
            .append(settings.emotePerformanceMode.ordinal)
            .append('|')
            .append(settings.chatDisplayMode.ordinal)
        favorites.take(MAX_PASSPORT_FAVORITES).forEach { fav ->
            val slug = sanitizeToken(fav.slug.ifBlank { fav.channelId })
            if (slug.isNotEmpty()) {
                val name = sanitizeToken(fav.displayName).take(MAX_DISPLAY_NAME_CHARS).ifEmpty { slug }
                sb.append('\n')
                    .append(fav.platform.ordinal)
                    .append('|')
                    .append(slug)
                    .append('|')
                    .append(name)
            }
        }
        val compressed = deflateBytes(sb.toString().toByteArray(Charsets.UTF_8))
        return PREFIX + UrlBase64.encode(compressed)
    }

    fun decode(rawPassport: String): DecodedPassport {
        val trimmed = rawPassport.trim()
        require(trimmed.startsWith(PREFIX) && trimmed.length <= MAX_ENCODED_CHARS) {
            "Неверный формат QR-паспорта StreamHub"
        }
        val compressed = UrlBase64.decode(trimmed.removePrefix(PREFIX))
        val text = inflateBounded(compressed).toString(Charsets.UTF_8)
        val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
        require(lines.isNotEmpty() && lines.first().startsWith("v1|")) {
            "Неподдерживаемая версия QR-паспорта"
        }
        val header = lines.first().split('|')
        val bufferProfile = PlayerBufferProfile.entries.getOrNull(header.getOrNull(1)?.toIntOrNull() ?: -1)
            ?: PlayerBufferProfile.BALANCED
        val emoteMode = EmotePerformanceMode.entries.getOrNull(header.getOrNull(2)?.toIntOrNull() ?: -1)
            ?: EmotePerformanceMode.STATIC
        val chatMode = ChatDisplayMode.entries.getOrNull(header.getOrNull(3)?.toIntOrNull() ?: -1)
            ?: ChatDisplayMode.OVERLAY

        val favorites = lines.drop(1).mapNotNull(::parseFavoriteLine)
            .distinctBy { it.compositeKey }
            .take(MAX_PASSPORT_FAVORITES)
        return DecodedPassport(
            favorites = favorites,
            bufferProfile = bufferProfile,
            emotePerformanceMode = emoteMode,
            chatDisplayMode = chatMode,
        )
    }

    fun generateQrMatrix(
        favorites: List<FavoriteChannel>,
        settings: AppSettings,
    ): QrCodeMatrix = QrMatrixGenerator.generate(encode(favorites, settings))

    suspend fun exportPassport(
        favoritesRepository: FavoritesRepository,
        settingsRepository: SettingsRepository,
    ): Pair<String, Int> {
        val favs = favoritesRepository.observeFavorites().first()
        val settings = settingsRepository.observeSettings().first()
        return encode(favs, settings) to favs.take(MAX_PASSPORT_FAVORITES).size
    }

    suspend fun importPassport(
        rawPassport: String,
        favoritesRepository: FavoritesRepository,
        settingsRepository: SettingsRepository,
    ): DecodedPassport {
        val decoded = decode(rawPassport)
        if (decoded.favorites.isNotEmpty()) {
            favoritesRepository.addFavorites(decoded.favorites)
        }
        settingsRepository.updateSettings { current ->
            current.copy(
                bufferProfile = decoded.bufferProfile,
                emotePerformanceMode = decoded.emotePerformanceMode,
                chatDisplayMode = decoded.chatDisplayMode,
                chatOverlayEnabled = decoded.chatDisplayMode != ChatDisplayMode.HIDDEN,
            )
        }
        return decoded
    }

    private fun parseFavoriteLine(line: String): FavoriteChannel? {
        val parts = line.split('|', limit = 3)
        if (parts.size < 2) return null
        val platform = Platform.entries.getOrNull(parts[0].toIntOrNull() ?: -1) ?: return null
        val parsed = ChannelUrlParser.parse(parts[1].trim(), platform) ?: return null
        val display = parts.getOrNull(2)?.trim()?.take(MAX_DISPLAY_NAME_CHARS).orEmpty()
            .ifEmpty { parsed.displayName }
        return FavoriteChannel(
            platform = platform,
            channelId = parsed.slug,
            slug = parsed.slug,
            displayName = display,
        )
    }

    private fun sanitizeToken(raw: String): String =
        raw.replace("|", "").replace("\n", "").replace("\r", "").trim()

    private fun deflateBytes(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        return try {
            deflater.setInput(input)
            deflater.finish()
            val out = ByteArrayOutputStream(input.size)
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val count = deflater.deflate(buf)
                if (count <= 0) break
                out.write(buf, 0, count)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun inflateBounded(input: ByteArray): ByteArray {
        val inflater = Inflater()
        return try {
            inflater.setInput(input)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            var total = 0
            while (!inflater.finished()) {
                val count = inflater.inflate(buf)
                if (count <= 0) {
                    require(inflater.finished()) { "Повреждённые данные QR-паспорта" }
                    break
                }
                total += count
                require(total <= MAX_DECOMPRESSED_BYTES) { "Превышен размер QR-паспорта" }
                out.write(buf, 0, count)
            }
            out.toByteArray()
        } catch (error: DataFormatException) {
            throw IllegalArgumentException("Повреждённые данные QR-паспорта", error)
        } finally {
            inflater.end()
        }
    }
}

private object UrlBase64 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    private val DECODE_TABLE = IntArray(128) { -1 }.apply {
        ALPHABET.forEachIndexed { idx, ch -> this[ch.code] = idx }
    }

    fun encode(data: ByteArray): String {
        val out = StringBuilder((data.size * 4 + 2) / 3)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val has1 = i + 1 < data.size
            val has2 = i + 2 < data.size
            val b1 = if (has1) data[i + 1].toInt() and 0xFF else 0
            val b2 = if (has2) data[i + 2].toInt() and 0xFF else 0
            out.append(ALPHABET[b0 ushr 2])
            out.append(ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            if (has1) out.append(ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
            if (has2) out.append(ALPHABET[b2 and 0x3F])
            i += 3
        }
        return out.toString()
    }

    fun decode(encoded: String): ByteArray {
        val clean = encoded.trimEnd('=')
        val out = ByteArrayOutputStream((clean.length * 3) / 4)
        var acc = 0
        var bits = 0
        for (ch in clean) {
            val code = ch.code
            val value = if (code in 0..127) DECODE_TABLE[code] else -1
            require(value >= 0) { "Недопустимый символ в QR-паспорте" }
            acc = (acc shl 6) or value
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((acc ushr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }
}
