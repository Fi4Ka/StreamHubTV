@file:Suppress("MatchingDeclarationName")

package tv.streamhub.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tv.streamhub.core.player.StreamPlayerController
import tv.streamhub.feature.companion.CompanionServerController
import tv.streamhub.feature.companion.CompanionServerState

/** KF-1 "Звук в телефон 2.0": 24 kHz ADPCM tap from the player, streamed to phones via the companion server. */
@Stable
internal class PhoneAudioController(
    private val controller: StreamPlayerController,
    private val companion: CompanionServerController?,
    private val scope: CoroutineScope,
) {
    var active by mutableStateOf(false)
        private set
    var dialogVisible by mutableStateOf(false)
        private set

    fun toggle() {
        if (active) disable() else enable()
    }

    fun hideDialog() {
        dialogVisible = false
    }

    fun showDialog() {
        if (active) dialogVisible = true
    }

    private fun enable() {
        val server = companion ?: return
        active = true
        dialogVisible = true
        scope.launch { server.start() }
        applyPrivateAudioTap(enabled = true, playerController = controller, companionController = server)
    }

    fun disable() {
        if (active) {
            applyPrivateAudioTap(enabled = false, playerController = controller, companionController = companion)
        }
        active = false
        dialogVisible = false
    }
}

@Composable
internal fun rememberPhoneAudioController(
    controller: StreamPlayerController,
    companion: CompanionServerController?,
): PhoneAudioController {
    val scope = rememberCoroutineScope()
    val phoneAudio = remember(controller, companion) { PhoneAudioController(controller, companion, scope) }
    DisposableEffect(phoneAudio) {
        onDispose { phoneAudio.disable() }
    }
    return phoneAudio
}

internal fun formatPhoneAudioStatus(clients: Int): String =
    "24 кГц ADPCM • без VLC • подключено телефонов: $clients"

@Composable
internal fun PhoneAudioDialog(
    phoneAudio: PhoneAudioController,
    companion: CompanionServerController?,
    modifier: Modifier = Modifier,
) {
    if (!phoneAudio.dialogVisible || companion == null) return
    val state by companion.state.collectAsStateWithLifecycle()
    val clients by companion.activePrivateAudioClientCount.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(
        modifier = modifier
            .background(Color(0xF2161B22), RoundedCornerShape(14.dp))
            .padding(horizontal = 28.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "🎧 Звук в телефон — отсканируйте QR",
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
        )
        PhoneAudioConnectionInfo(state)
        Text(text = formatPhoneAudioStatus(clients), color = Color(0xFF53FC18), fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = phoneAudio::hideDialog, modifier = Modifier.focusRequester(focus)) {
                Text(text = "Скрыть")
            }
            Button(onClick = phoneAudio::disable) { Text(text = "Отключить") }
        }
    }
}

@Composable
private fun PhoneAudioConnectionInfo(state: CompanionServerState) {
    state.qrMatrix?.let { QrCodeView(matrix = it, sizeDp = 144.dp) }
    val url = state.localUrl
    Text(
        text = when {
            state.errorMessage != null -> state.errorMessage.orEmpty()
            url != null -> "$url   PIN: ${state.sessionPin}"
            else -> "Запуск сервера…"
        },
        color = Color(0xFFB4C0CE),
        fontSize = 13.sp,
    )
}
