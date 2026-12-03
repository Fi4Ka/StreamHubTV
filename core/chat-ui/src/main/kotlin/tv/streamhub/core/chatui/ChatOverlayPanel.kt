package tv.streamhub.core.chatui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.ImageLoader
import coil.compose.AsyncImage
import tv.streamhub.core.domain.model.ChatBadge
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.emotes.ChatToken
import tv.streamhub.core.emotes.EmoteRegistry
import tv.streamhub.core.emotes.imageUrlForMode

private val ChatPanelBackground = Color(0xFF0E1117)
private val ChatTextColor = Color(0xFFEDF2F7)
private val ChatMutedColor = Color(0xFFA0AEC0)

@Composable
fun ChatOverlayPanel(
    messages: List<ChatMessage>,
    emoteRegistry: EmoteRegistry,
    emoteMode: EmotePerformanceMode,
    displayMode: ChatDisplayMode,
    modifier: Modifier = Modifier,
    opacity: Float = 0.72f,
    fontScale: Float = 1.0f,
    imageLoader: ImageLoader? = null,
) {
    if (displayMode == ChatDisplayMode.HIDDEN) return

    val resolvedImageLoader = imageLoader ?: rememberChatEmoteImageLoader(emoteMode)
    val emoteRevision by emoteRegistry.revision.collectAsState()
    val listState = rememberLazyListState()
    val lastMessageId = messages.lastOrNull()?.id

    LaunchedEffect(lastMessageId) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    val backgroundColor = when (displayMode) {
        ChatDisplayMode.SIDEBAR -> ChatPanelBackground
        ChatDisplayMode.OVERLAY -> ChatPanelBackground.copy(alpha = opacity.coerceIn(0.15f, 0.95f))
        ChatDisplayMode.HIDDEN -> ChatPanelBackground
    }
    val shape = if (displayMode == ChatDisplayMode.SIDEBAR) {
        RoundedCornerShape(0.dp)
    } else {
        RoundedCornerShape(12.dp)
    }

    Box(
        modifier = modifier
            .background(color = backgroundColor, shape = shape)
            .padding(12.dp),
    ) {
        if (messages.isEmpty()) {
            ChatEmptyState(fontScale = fontScale)
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(messages, key = { it.id }) { msg ->
                    ChatMessageItem(
                        message = msg,
                        emoteRegistry = emoteRegistry,
                        emoteRevision = emoteRevision,
                        emoteMode = emoteMode,
                        imageLoader = resolvedImageLoader,
                        fontScale = fontScale,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatEmptyState(fontScale: Float) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "Чат трансляции",
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            fontSize = (15f * fontScale).sp,
        )
        Text(
            text = "Ожидание сообщений...",
            color = ChatMutedColor,
            fontSize = (13f * fontScale).sp,
        )
    }
}

@Composable
private fun ChatMessageItem(
    message: ChatMessage,
    emoteRegistry: EmoteRegistry,
    emoteRevision: Int,
    emoteMode: EmotePerformanceMode,
    imageLoader: ImageLoader,
    fontScale: Float,
) {
    val tokens = remember(message.id, message.text, message.emotes, emoteRevision) {
        emoteRegistry.tokenize(message.text, message.emotes)
    }
    val rendered = remember(message.id, tokens, emoteMode, fontScale) {
        buildRenderedMessage(
            message = message,
            tokens = tokens,
            emoteMode = emoteMode,
            imageLoader = imageLoader,
            fontScale = fontScale,
        )
    }

    Text(
        text = rendered.annotatedText,
        inlineContent = rendered.inlineContent,
        color = ChatTextColor,
        fontSize = (14f * fontScale).sp,
        lineHeight = (20f * fontScale).sp,
    )
}

private data class RenderedChatMessage(
    val annotatedText: AnnotatedString,
    val inlineContent: Map<String, InlineTextContent>,
)

private fun buildRenderedMessage(
    message: ChatMessage,
    tokens: List<ChatToken>,
    emoteMode: EmotePerformanceMode,
    imageLoader: ImageLoader,
    fontScale: Float,
): RenderedChatMessage {
    val inlineContent = mutableMapOf<String, InlineTextContent>()
    val badgeSize = (16f * fontScale).sp
    val emoteSize = (22f * fontScale).sp

    val text = buildAnnotatedString {
        if (emoteMode != EmotePerformanceMode.DISABLED) {
            appendBadges(
                badges = message.badges,
                badgeSize = badgeSize,
                imageLoader = imageLoader,
                inlineContent = inlineContent,
            )
        }
        withStyle(
            SpanStyle(
                color = Color(message.authorColorHex),
                fontWeight = FontWeight.Bold,
            ),
        ) {
            append(message.authorName)
            append(": ")
        }
        appendTokens(
            tokens = tokens,
            emoteMode = emoteMode,
            emoteSize = emoteSize,
            imageLoader = imageLoader,
            inlineContent = inlineContent,
        )
    }
    return RenderedChatMessage(annotatedText = text, inlineContent = inlineContent)
}

private fun AnnotatedString.Builder.appendBadges(
    badges: List<ChatBadge>,
    badgeSize: androidx.compose.ui.unit.TextUnit,
    imageLoader: ImageLoader,
    inlineContent: MutableMap<String, InlineTextContent>,
) {
    badges.forEachIndexed { index, badge ->
        if (badge.imageUrl.isBlank()) return@forEachIndexed
        val key = "badge_${index}_${badge.id}"
        appendInlineContent(key, "[${badge.title}]")
        append(' ')
        inlineContent[key] = InlineTextContent(
            placeholder = Placeholder(
                width = badgeSize,
                height = badgeSize,
                placeholderVerticalAlign = PlaceholderVerticalAlign.Center,
            ),
        ) {
            AsyncImage(
                model = badge.imageUrl,
                imageLoader = imageLoader,
                contentDescription = badge.title,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private fun AnnotatedString.Builder.appendTokens(
    tokens: List<ChatToken>,
    emoteMode: EmotePerformanceMode,
    emoteSize: androidx.compose.ui.unit.TextUnit,
    imageLoader: ImageLoader,
    inlineContent: MutableMap<String, InlineTextContent>,
) {
    tokens.forEachIndexed { index, token ->
        when (token) {
            is ChatToken.Text -> append(token.text)
            is ChatToken.EmoteToken -> {
                val primaryUrl = token.emote.imageUrlForMode(emoteMode)
                if (primaryUrl == null) {
                    append(token.emote.code)
                } else {
                    val key = "emote_${index}_${token.emote.id}"
                    appendInlineContent(key, token.emote.code)
                    inlineContent[key] = createEmoteInlineContent(
                        token = token,
                        primaryUrl = primaryUrl,
                        emoteMode = emoteMode,
                        emoteSize = emoteSize,
                        imageLoader = imageLoader,
                    )
                }
            }
        }
    }
}

private fun createEmoteInlineContent(
    token: ChatToken.EmoteToken,
    primaryUrl: String,
    emoteMode: EmotePerformanceMode,
    emoteSize: androidx.compose.ui.unit.TextUnit,
    imageLoader: ImageLoader,
): InlineTextContent = InlineTextContent(
    placeholder = Placeholder(
        width = emoteSize,
        height = emoteSize,
        placeholderVerticalAlign = PlaceholderVerticalAlign.Center,
    ),
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = primaryUrl,
            imageLoader = imageLoader,
            contentDescription = token.emote.code,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
        token.overlays.forEach { overlay ->
            val overlayUrl = overlay.imageUrlForMode(emoteMode)
            if (overlayUrl != null) {
                AsyncImage(
                    model = overlayUrl,
                    imageLoader = imageLoader,
                    contentDescription = overlay.code,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
