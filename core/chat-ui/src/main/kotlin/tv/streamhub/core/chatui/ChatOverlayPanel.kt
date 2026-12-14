package tv.streamhub.core.chatui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.LocalTextStyle
import androidx.tv.material3.Text
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import kotlinx.coroutines.delay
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
private const val BADGE_DECODE_PX = 36
private const val EMOTE_DECODE_HEIGHT_PX = 64
private const val MIN_EMOTE_WIDTH_FACTOR = 0.6f
private const val MAX_EMOTE_WIDTH_FACTOR = 3.0f
internal const val FLOATING_CHAT_QUIET_TIMEOUT_MS = 15_000L
private const val FLOATING_CHAT_FADE_OUT_MS = 600

internal val FloatingOutlinedTextShadow = Shadow(
    color = Color(0xEE000000),
    offset = Offset(1.5f, 1.5f),
    blurRadius = 4f,
)

data class ChatPanelOptions(
    val opacity: Float = 0.72f,
    val fontScale: Float = 1.0f,
    val hideBots: Boolean = true,
    val hideCommands: Boolean = false,
    val highlightNickname: String? = null,
    val showPlatformTag: Boolean = false,
    val autoFadeWhenQuiet: Boolean = false,
)

@Composable
fun ChatOverlayPanel(
    messages: List<ChatMessage>,
    emoteRegistry: EmoteRegistry,
    emoteMode: EmotePerformanceMode,
    displayMode: ChatDisplayMode,
    modifier: Modifier = Modifier,
    options: ChatPanelOptions = ChatPanelOptions(),
    imageLoader: ImageLoader? = null,
    autoFadeWhenQuiet: Boolean = options.autoFadeWhenQuiet,
) {
    if (displayMode == ChatDisplayMode.HIDDEN) return

    val resolvedImageLoader = imageLoader ?: rememberChatEmoteImageLoader(emoteMode)
    val emoteRevision by emoteRegistry.revision.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val collapsedReversed = remember(messages, options.hideBots, options.hideCommands) {
        val filtered = messages.filter {
            ChatMessageFilter.shouldShow(it, options.hideBots, options.hideCommands)
        }
        ChatMessageFilter.collapseSpam(filtered).asReversed()
    }
    val newestItem = collapsedReversed.firstOrNull()
    LaunchedEffect(newestItem?.message?.id, newestItem?.repeatCount) {
        if (collapsedReversed.isNotEmpty()) {
            listState.scrollToItem(0)
        }
    }

    val panelAlpha = rememberFloatingChatAlpha(
        displayMode = displayMode,
        autoFadeWhenQuiet = autoFadeWhenQuiet,
        newestMessageId = newestItem?.message?.id,
        newestRepeatCount = newestItem?.repeatCount,
        totalMessageCount = messages.size,
    )
    val backgroundColor = resolveChatBackgroundColor(displayMode, options.opacity)
    val textShadow = resolveChatTextShadow(displayMode)
    val panelModifier = when (displayMode) {
        ChatDisplayMode.FLOATING_OUTLINED -> modifier
            .graphicsLayer { alpha = panelAlpha }
            .padding(12.dp)
        ChatDisplayMode.SIDEBAR -> modifier
            .background(color = backgroundColor, shape = RoundedCornerShape(0.dp))
            .padding(12.dp)
        ChatDisplayMode.OVERLAY,
        ChatDisplayMode.HIDDEN,
        -> modifier
            .background(color = backgroundColor, shape = RoundedCornerShape(12.dp))
            .padding(12.dp)
    }

    Box(modifier = panelModifier) {
        if (collapsedReversed.isEmpty()) {
            ChatEmptyState(fontScale = options.fontScale, textShadow = textShadow)
        } else {
            LazyColumn(
                state = listState,
                reverseLayout = true,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom),
            ) {
                items(
                    items = collapsedReversed,
                    key = { it.message.id },
                    contentType = { "chat_msg" },
                ) { item ->
                    ChatMessageItem(
                        item = item,
                        emoteRegistry = emoteRegistry,
                        emoteRevision = emoteRevision,
                        emoteMode = emoteMode,
                        imageLoader = resolvedImageLoader,
                        options = options,
                        textShadow = textShadow,
                    )
                }
            }
        }
    }
}

@Composable
private fun rememberFloatingChatAlpha(
    displayMode: ChatDisplayMode,
    autoFadeWhenQuiet: Boolean,
    newestMessageId: String?,
    newestRepeatCount: Int?,
    totalMessageCount: Int,
): Float {
    val shouldAutoFade = displayMode == ChatDisplayMode.FLOATING_OUTLINED && autoFadeWhenQuiet
    val activityToken = remember(newestMessageId, newestRepeatCount, totalMessageCount) {
        Triple(newestMessageId, newestRepeatCount, totalMessageCount)
    }
    var quietExpiredForToken by remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(shouldAutoFade, activityToken) {
        if (!shouldAutoFade) {
            quietExpiredForToken = null
        } else {
            delay(FLOATING_CHAT_QUIET_TIMEOUT_MS + 1L)
            quietExpiredForToken = activityToken
        }
    }
    val targetAlpha = if (shouldAutoFade && quietExpiredForToken == activityToken) 0f else 1f
    val animatedAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = if (targetAlpha == 0f) {
            tween(durationMillis = FLOATING_CHAT_FADE_OUT_MS)
        } else {
            snap()
        },
        label = "floating_chat_alpha",
    )
    return animatedAlpha
}

internal fun resolveChatBackgroundColor(
    displayMode: ChatDisplayMode,
    opacity: Float,
): Color = when (displayMode) {
    ChatDisplayMode.SIDEBAR -> ChatPanelBackground
    ChatDisplayMode.OVERLAY -> ChatPanelBackground.copy(alpha = opacity.coerceIn(0.15f, 0.95f))
    ChatDisplayMode.FLOATING_OUTLINED -> Color.Transparent
    ChatDisplayMode.HIDDEN -> Color.Transparent
}

internal fun resolveChatTextShadow(displayMode: ChatDisplayMode): Shadow? =
    if (displayMode == ChatDisplayMode.FLOATING_OUTLINED) {
        FloatingOutlinedTextShadow
    } else {
        null
    }

internal fun shouldFadeFloatingChat(
    displayMode: ChatDisplayMode,
    autoFadeWhenQuiet: Boolean,
    quietDurationMs: Long,
): Boolean = displayMode == ChatDisplayMode.FLOATING_OUTLINED &&
    autoFadeWhenQuiet &&
    quietDurationMs > FLOATING_CHAT_QUIET_TIMEOUT_MS

private fun ensureReadableOnDark(color: Color): Color {
    val luminance = 0.2126f * color.red + 0.7152f * color.green + 0.0722f * color.blue
    if (luminance >= 0.24f) return color
    val boost = ((0.36f - luminance) / 0.36f).coerceIn(0.35f, 0.72f)
    return Color(
        red = (color.red + (1f - color.red) * boost).coerceIn(0f, 1f),
        green = (color.green + (1f - color.green) * boost).coerceIn(0f, 1f),
        blue = (color.blue + (1f - color.blue) * boost).coerceIn(0f, 1f),
        alpha = color.alpha,
    )
}

@Composable
private fun ChatEmptyState(fontScale: Float, textShadow: Shadow? = null) {
    val textStyle = LocalTextStyle.current.copy(shadow = textShadow)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "Чат трансляции",
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            fontSize = (15f * fontScale).sp,
            style = textStyle,
        )
        Text(
            text = "Ожидание сообщений...",
            color = ChatMutedColor,
            fontSize = (13f * fontScale).sp,
            style = textStyle,
        )
    }
}

@Composable
private fun ChatMessageItem(
    item: CollapsedChatItem,
    emoteRegistry: EmoteRegistry,
    emoteRevision: Int,
    emoteMode: EmotePerformanceMode,
    imageLoader: ImageLoader,
    options: ChatPanelOptions,
    textShadow: Shadow? = null,
) {
    val message = item.message
    val repeatCount = item.repeatCount
    val fontScale = options.fontScale
    val tokens = remember(message.id, message.text, message.emotes, emoteRevision) {
        emoteRegistry.tokenize(message.text, message.emotes)
    }
    val baseRendered = remember(
        message.id,
        tokens,
        emoteMode,
        imageLoader,
        fontScale,
        options.showPlatformTag,
        textShadow,
    ) {
        buildBaseRenderedMessage(
            message = message,
            tokens = tokens,
            emoteMode = emoteMode,
            imageLoader = imageLoader,
            fontScale = fontScale,
            showPlatformTag = options.showPlatformTag,
            textShadow = textShadow,
        )
    }
    val displayText = remember(baseRendered.annotatedText, repeatCount, textShadow) {
        appendRepeatCountSuffix(baseRendered.annotatedText, repeatCount, textShadow)
    }
    val isMentioned = remember(message.id, message.text, options.highlightNickname) {
        ChatMessageFilter.mentionsUser(message.text, options.highlightNickname)
    }
    val itemModifier = when {
        message.isSystemHighlight -> Modifier
            .fillMaxWidth()
            .background(Color(0x334C9AFF), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 3.dp)
        isMentioned -> Modifier
            .fillMaxWidth()
            .background(Color(0x33D29922), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 3.dp)
        else -> Modifier.fillMaxWidth()
    }
    val textStyle = LocalTextStyle.current.copy(shadow = textShadow)

    Column(modifier = itemModifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (!message.replyParentAuthor.isNullOrBlank()) {
            val replyPreview = message.replyParentText?.take(56).orEmpty()
            Text(
                text = "↩ @${message.replyParentAuthor}: $replyPreview",
                color = ChatMutedColor,
                fontSize = (11.5f * fontScale).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = textStyle,
            )
        }
        Text(
            text = displayText,
            inlineContent = baseRendered.inlineContent,
            color = if (message.isAction) Color(message.authorColorHex) else ChatTextColor,
            fontStyle = if (message.isAction) FontStyle.Italic else FontStyle.Normal,
            fontSize = (14f * fontScale).sp,
            lineHeight = (20f * fontScale).sp,
            style = textStyle,
        )
    }
}

internal data class RenderedChatMessage(
    val annotatedText: AnnotatedString,
    val inlineContent: Map<String, InlineTextContent>,
)

internal fun buildBaseRenderedMessage(
    message: ChatMessage,
    tokens: List<ChatToken>,
    emoteMode: EmotePerformanceMode,
    imageLoader: ImageLoader?,
    fontScale: Float,
    showPlatformTag: Boolean = false,
    textShadow: Shadow? = null,
): RenderedChatMessage {
    val inlineContent = LinkedHashMap<String, InlineTextContent>()
    val badgeSize = (16f * fontScale).sp
    val emoteSize = (22f * fontScale).sp

    val text = buildAnnotatedString {
        if (showPlatformTag) {
            withStyle(
                SpanStyle(
                    color = Color(message.platform.accentColorHex),
                    fontWeight = FontWeight.Bold,
                    shadow = textShadow,
                ),
            ) {
                append("[${message.platform.shortBadge}] ")
            }
        }
        if (emoteMode != EmotePerformanceMode.DISABLED && imageLoader != null) {
            appendBadges(
                badges = message.badges,
                badgeSize = badgeSize,
                imageLoader = imageLoader,
                inlineContent = inlineContent,
            )
        }
        withStyle(
            SpanStyle(
                color = ensureReadableOnDark(Color(message.authorColorHex)),
                fontWeight = FontWeight.Bold,
                shadow = textShadow,
            ),
        ) {
            append(message.authorName)
            append(if (message.isAction) " " else ": ")
        }
        if (textShadow != null) {
            withStyle(SpanStyle(shadow = textShadow)) {
                appendTokens(
                    tokens = tokens,
                    emoteMode = emoteMode,
                    emoteSize = emoteSize,
                    imageLoader = imageLoader,
                    inlineContent = inlineContent,
                )
            }
        } else {
            appendTokens(
                tokens = tokens,
                emoteMode = emoteMode,
                emoteSize = emoteSize,
                imageLoader = imageLoader,
                inlineContent = inlineContent,
            )
        }
    }
    return RenderedChatMessage(annotatedText = text, inlineContent = inlineContent)
}

internal fun appendRepeatCountSuffix(
    baseText: AnnotatedString,
    repeatCount: Int,
    textShadow: Shadow? = null,
): AnnotatedString {
    if (repeatCount <= 1) return baseText
    return buildAnnotatedString {
        append(baseText)
        withStyle(
            SpanStyle(
                color = Color(0xFF53FC18),
                fontWeight = FontWeight.Bold,
                shadow = textShadow,
            ),
        ) {
            append(" ×$repeatCount")
        }
    }
}

private fun AnnotatedString.Builder.appendBadges(
    badges: List<ChatBadge>,
    badgeSize: androidx.compose.ui.unit.TextUnit,
    imageLoader: ImageLoader,
    inlineContent: MutableMap<String, InlineTextContent>,
) {
    badges.forEachIndexed { index, badge ->
        if (badge.imageUrl.isBlank()) {
            val pillColor = badgeAccentColor(badge.id)
            withStyle(
                SpanStyle(
                    color = Color.White,
                    background = pillColor,
                    fontWeight = FontWeight.Bold,
                ),
            ) {
                append(" ${badge.title} ")
            }
            append(' ')
            return@forEachIndexed
        }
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
            val context = LocalContext.current
            val request = remember(badge.imageUrl) {
                ImageRequest.Builder(context)
                    .data(badge.imageUrl)
                    .size(BADGE_DECODE_PX, BADGE_DECODE_PX)
                    .precision(Precision.INEXACT)
                    .build()
            }
            AsyncImage(
                model = request,
                imageLoader = imageLoader,
                contentDescription = badge.title,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private fun badgeAccentColor(badgeId: String): Color = when (badgeId) {
    "broadcaster" -> Color(0xFFD93025)
    "moderator" -> Color(0xFF1E8E3E)
    "vip" -> Color(0xFFD0389E)
    else -> Color(0xFF3B6FD8)
}

private fun AnnotatedString.Builder.appendTokens(
    tokens: List<ChatToken>,
    emoteMode: EmotePerformanceMode,
    emoteSize: androidx.compose.ui.unit.TextUnit,
    imageLoader: ImageLoader?,
    inlineContent: MutableMap<String, InlineTextContent>,
) {
    tokens.forEachIndexed { index, token ->
        when (token) {
            is ChatToken.Text -> append(token.text)
            is ChatToken.EmoteToken -> {
                val primaryUrl = token.emote.imageUrlForMode(emoteMode)
                if (primaryUrl == null || imageLoader == null) {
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
): InlineTextContent {
    val widthFactor = token.emote.aspectRatio.coerceIn(MIN_EMOTE_WIDTH_FACTOR, MAX_EMOTE_WIDTH_FACTOR)
    val decodeWidthPx = (EMOTE_DECODE_HEIGHT_PX * widthFactor).toInt().coerceAtLeast(32)
    return InlineTextContent(
        placeholder = Placeholder(
            width = emoteSize * widthFactor,
            height = emoteSize,
            placeholderVerticalAlign = PlaceholderVerticalAlign.Center,
        ),
    ) {
        val context = LocalContext.current
        val primaryRequest = remember(primaryUrl, decodeWidthPx) {
            ImageRequest.Builder(context)
                .data(primaryUrl)
                .size(decodeWidthPx, EMOTE_DECODE_HEIGHT_PX)
                .precision(Precision.INEXACT)
                .build()
        }
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = primaryRequest,
                imageLoader = imageLoader,
                contentDescription = token.emote.code,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
            token.overlays.forEach { overlay ->
                val overlayUrl = overlay.imageUrlForMode(emoteMode)
                if (overlayUrl != null) {
                    val overlayRequest = remember(overlayUrl, decodeWidthPx) {
                        ImageRequest.Builder(context)
                            .data(overlayUrl)
                            .size(decodeWidthPx, EMOTE_DECODE_HEIGHT_PX)
                            .precision(Precision.INEXACT)
                            .build()
                    }
                    AsyncImage(
                        model = overlayRequest,
                        imageLoader = imageLoader,
                        contentDescription = overlay.code,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}
