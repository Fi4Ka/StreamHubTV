package tv.streamhub.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.StreamCategoryMatcher

private const val MAX_MATCHING_GAME_CHIPS = 8

internal fun buildVoiceRecognitionIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    putExtra(RecognizerIntent.EXTRA_PROMPT, "Скажите ник стримера или название игры")
}

internal fun isVoiceSearchSupported(context: Context): Boolean =
    runCatching { buildVoiceRecognitionIntent().resolveActivity(context.packageManager) != null }
        .getOrDefault(false)

@Composable
internal fun VoiceSearchActionButton(
    onRecognizedQuery: (String) -> Unit,
) {
    val context = LocalContext.current
    val supported = remember(context) { isVoiceSearchSupported(context) }
    if (!supported) return
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spoken.isNotEmpty()) {
                onRecognizedQuery(spoken)
            }
        }
    }
    Button(
        onClick = { runCatching { launcher.launch(buildVoiceRecognitionIntent()) } },
    ) {
        Text(text = "🎤 Голос")
    }
}

internal fun findMatchingGameCategories(
    query: String,
    candidateCategories: List<String>,
    results: List<Channel>,
): List<String> {
    val cleanQuery = query.trim()
    val fromResults = results.mapNotNull { ch -> ch.liveCategoryName?.trim()?.takeIf { it.isNotEmpty() } }
    val pool = (candidateCategories + fromResults)
        .map { StreamCategoryMatcher.displayLabel(it) }
        .filter { it.isNotBlank() }
        .distinctBy { StreamCategoryMatcher.canonicalKey(it) }
    if (cleanQuery.isEmpty()) return emptyList()
    return pool.filter { cat ->
        cat.contains(cleanQuery, ignoreCase = true) ||
            StreamCategoryMatcher.matches(cat, cleanQuery)
    }.take(MAX_MATCHING_GAME_CHIPS)
}

@Composable
internal fun SearchMatchingCategoriesRow(
    categories: List<String>,
    onSelectCategory: (String) -> Unit,
) {
    if (categories.isEmpty()) return
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "🎮 Игры:",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(categories, key = { "match_cat_$it" }, contentType = { "match_cat_chip" }) { cat ->
                Button(onClick = { onSelectCategory(cat) }) {
                    Text(text = cat)
                }
            }
        }
    }
}

@Composable
internal fun SearchCardLiveMetadata(channel: Channel) {
    val category = channel.liveCategoryName?.takeIf { it.isNotBlank() }
    val title = channel.liveTitle?.takeIf { it.isNotBlank() }
    if (category != null) {
        Text(
            text = "🎮 $category",
            color = MaterialTheme.colorScheme.primary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (title != null) {
        Text(
            text = title,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    } else if (!channel.isLive && category == null) {
        Text(
            text = "Офлайн • OK записи и клипы",
            color = Color(0xFF7D8A9E),
            fontSize = 12.sp,
            maxLines = 1,
        )
    }
}
