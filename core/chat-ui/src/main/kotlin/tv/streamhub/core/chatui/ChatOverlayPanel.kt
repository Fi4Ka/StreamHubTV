package tv.streamhub.core.chatui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.streamhub.core.domain.model.ChatMessage

@Composable
fun ChatOverlayPanel(
    messages: List<ChatMessage>,
    modifier: Modifier = Modifier,
    opacity: Float = 0.72f,
    fontScale: Float = 1.0f,
) {
    Box(
        modifier = modifier
            .background(
                color = Color(0xFF0E1117).copy(alpha = opacity.coerceIn(0.15f, 0.95f)),
                shape = RoundedCornerShape(12.dp),
            )
            .padding(12.dp),
    ) {
        if (messages.isEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Чат трансляции",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = (15f * fontScale).sp,
                )
                Text(
                    text = "Ожидание сообщений (подключение чата и 7TV/BTTV/FFZ — Фаза 2)",
                    color = Color(0xFFA0AEC0),
                    fontSize = (13f * fontScale).sp,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(messages, key = { it.id }) { msg ->
                    Text(
                        text = buildAnnotatedString {
                            withStyle(
                                SpanStyle(
                                    color = Color(msg.authorColorHex),
                                    fontWeight = FontWeight.Bold,
                                ),
                            ) {
                                append(msg.authorName)
                                append(": ")
                            }
                            append(msg.text)
                        },
                        color = Color(0xFFEDF2F7),
                        fontSize = (14f * fontScale).sp,
                        lineHeight = (19f * fontScale).sp,
                    )
                }
            }
        }
    }
}
