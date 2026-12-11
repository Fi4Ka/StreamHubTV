package tv.streamhub.core.chatui

import java.util.Locale
import tv.streamhub.core.domain.model.ChatMessage

data class CollapsedChatItem(
    val message: ChatMessage,
    val repeatCount: Int = 1,
)

object ChatMessageFilter {
    private const val DEFAULT_SPAM_COLLAPSE_WINDOW_MS = 10_000L
    private val KNOWN_BOT_USERNAMES: Set<String> = setOf(
        "nightbot",
        "streamelements",
        "moobot",
        "fossabot",
        "streamlabs",
        "wizebot",
        "botrix",
        "kickbot",
        "chatbot",
        "vkchatbot",
        "soundalerts",
        "kofistreambot",
        "playwithviewersbot",
        "own3d",
    )

    fun isKnownBot(authorName: String): Boolean =
        authorName.trim().lowercase(Locale.ROOT) in KNOWN_BOT_USERNAMES

    fun isBotCommand(text: String): Boolean {
        val trimmed = text.trimStart()
        return trimmed.length >= 2 && trimmed[0] == '!' && !trimmed[1].isWhitespace()
    }

    fun shouldShow(
        message: ChatMessage,
        hideBots: Boolean,
        hideCommands: Boolean,
    ): Boolean {
        if (hideBots && isKnownBot(message.authorName)) return false
        if (hideCommands && isBotCommand(message.text)) return false
        return true
    }

    fun mentionsUser(text: String, nickname: String?): Boolean {
        val cleanNick = nickname?.trim()?.removePrefix("@")?.takeIf { it.length >= 2 } ?: return false
        val lowerText = text.lowercase(Locale.ROOT)
        val lowerNick = cleanNick.lowercase(Locale.ROOT)
        var idx = lowerText.indexOf(lowerNick)
        while (idx >= 0) {
            val beforeOk = idx == 0 || !lowerText[idx - 1].isLetterOrDigit()
            val afterIdx = idx + lowerNick.length
            val afterOk = afterIdx >= lowerText.length || !lowerText[afterIdx].isLetterOrDigit()
            if (beforeOk && afterOk) return true
            idx = lowerText.indexOf(lowerNick, idx + 1)
        }
        return false
    }

    fun collapseSpam(
        messages: List<ChatMessage>,
        windowMs: Long = DEFAULT_SPAM_COLLAPSE_WINDOW_MS,
    ): List<CollapsedChatItem> {
        if (messages.isEmpty()) return emptyList()
        val result = ArrayList<CollapsedChatItem>(messages.size)
        var lastNormalizedKey = ""
        for (msg in messages) {
            val normalizedKey = normalizeSpamKey(msg.text)
            val prev = result.lastOrNull()
            val canCollapse = prev != null &&
                normalizedKey.isNotEmpty() &&
                normalizedKey == lastNormalizedKey &&
                msg.replyParentAuthor == null &&
                prev.message.replyParentAuthor == null &&
                (msg.timestampEpochMs - prev.message.timestampEpochMs) in 0L..windowMs
            if (canCollapse) {
                result[result.lastIndex] = prev!!.copy(repeatCount = prev.repeatCount + 1)
            } else {
                result += CollapsedChatItem(message = msg, repeatCount = 1)
                lastNormalizedKey = normalizedKey
            }
        }
        return result
    }

    private fun normalizeSpamKey(raw: String): String {
        val sb = StringBuilder(raw.length)
        var inWhitespace = true
        for (ch in raw) {
            if (ch.isWhitespace()) {
                if (!inWhitespace) {
                    sb.append(' ')
                    inWhitespace = true
                }
            } else {
                sb.append(ch.lowercaseChar())
                inWhitespace = false
            }
        }
        if (sb.isNotEmpty() && sb[sb.length - 1] == ' ') {
            sb.setLength(sb.length - 1)
        }
        return sb.toString()
    }
}
