package tv.streamhub.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.WatchHistoryEntry

internal data class PlayerChannelDrawerItem(
    val stream: StreamInfo,
    val tag: String,
)

internal object PlayerChannelDrawer {
    fun buildItems(
        favoriteLiveStreams: List<StreamInfo>,
        watchHistory: List<WatchHistoryEntry>,
        liveStreams: List<StreamInfo>,
        activeCompositeKey: String,
        limit: Int = 14,
    ): List<PlayerChannelDrawerItem> = buildQuickDrawerChannels(
        favoriteLiveStreams = favoriteLiveStreams,
        watchHistory = watchHistory,
        liveStreams = liveStreams,
        activeCompositeKey = activeCompositeKey,
        limit = limit,
    )
}

@Composable
internal fun PlayerChannelSwitcherBar(
    favoriteLiveStreams: List<StreamInfo>,
    watchHistory: List<WatchHistoryEntry>,
    liveStreams: List<StreamInfo>,
    activeCompositeKey: String,
    onSelectStream: (StreamInfo) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val items = remember(favoriteLiveStreams, watchHistory, liveStreams, activeCompositeKey) {
        buildQuickDrawerChannels(
            favoriteLiveStreams = favoriteLiveStreams,
            watchHistory = watchHistory,
            liveStreams = liveStreams,
            activeCompositeKey = activeCompositeKey,
        )
    }
    val initialFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { initialFocus.requestFocus() }
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xE6161B22), RoundedCornerShape(10.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = if (items.isEmpty()) {
                "📺 Быстрое переключение каналов • нет других активных каналов"
            } else {
                "📺 Быстрая шторка каналов (★ избранные в эфире • ↺ недавние • OK — переключить)"
            },
            color = Color(0xFF90CAF9),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(end = 16.dp),
        ) {
            items(items.size, key = { idx -> items[idx].stream.channel.compositeKey }) { index ->
                val item = items[index]
                val s = item.stream
                val viewersSuffix = if (s.viewerCount > 0) " • ${formatViewerCount(s.viewerCount)}" else ""
                val uptimeSuffix = formatLiveUptimeCompact(s.startedAtEpochMs)?.let { " • ⏱ $it" }.orEmpty()
                val btnMod = if (index == 0) Modifier.focusRequester(initialFocus) else Modifier
                Button(
                    onClick = {
                        onSelectStream(s)
                        onDismiss()
                    },
                    modifier = btnMod,
                ) {
                    Text(
                        text = "${item.tag} [${s.channel.platform.shortBadge}] " +
                            "${s.channel.displayName}$viewersSuffix$uptimeSuffix",
                    )
                }
            }
            item(key = "drawer_close") {
                val closeMod = if (items.isEmpty()) Modifier.focusRequester(initialFocus) else Modifier
                Button(onClick = onDismiss, modifier = closeMod) {
                    Text(text = "Закрыть")
                }
            }
        }
    }
}

internal fun buildQuickDrawerChannels(
    favoriteLiveStreams: List<StreamInfo>,
    watchHistory: List<WatchHistoryEntry>,
    liveStreams: List<StreamInfo>,
    activeCompositeKey: String,
    limit: Int = 14,
): List<PlayerChannelDrawerItem> {
    val result = ArrayList<PlayerChannelDrawerItem>(limit)
    val seen = HashSet<String>()
    seen.add(activeCompositeKey)
    val liveByKey = (favoriteLiveStreams + liveStreams).associateBy { it.channel.compositeKey }

    favoriteLiveStreams.forEach { stream ->
        if (result.size < limit && seen.add(stream.channel.compositeKey)) {
            result += PlayerChannelDrawerItem(stream = stream, tag = "★")
        }
    }
    watchHistory.forEach { entry ->
        if (result.size < limit && seen.add(entry.compositeKey)) {
            val liveMatch = liveByKey[entry.compositeKey]
            val stream = liveMatch ?: StreamInfo(
                channel = entry.toChannel(),
                title = entry.title.ifBlank { entry.displayName },
                categoryName = entry.categoryName,
            )
            result += PlayerChannelDrawerItem(
                stream = stream,
                tag = if (liveMatch != null) "↺ LIVE" else "↺",
            )
        }
    }
    liveStreams.forEach { stream ->
        if (result.size < limit && seen.add(stream.channel.compositeKey)) {
            result += PlayerChannelDrawerItem(stream = stream, tag = "●")
        }
    }
    return result
}
