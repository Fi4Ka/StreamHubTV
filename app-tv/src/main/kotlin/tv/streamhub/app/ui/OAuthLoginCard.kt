package tv.streamhub.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.feature.companion.QrCodeMatrix

sealed interface TwitchOAuthUiState {
    data object Idle : TwitchOAuthUiState
    data object RequestingCode : TwitchOAuthUiState
    data class WaitingForUser(
        val userCode: String,
        val verificationUri: String,
        val qrMatrix: QrCodeMatrix,
        val expiresAtEpochMs: Long,
    ) : TwitchOAuthUiState
    data class WaitingForDirectQr(
        val platform: Platform,
        val qrMatrix: QrCodeMatrix,
        val expiresAtEpochMs: Long,
    ) : TwitchOAuthUiState
    data class ImportingFollows(val username: String) : TwitchOAuthUiState
    data class Connected(
        val username: String,
        val importedCount: Int? = null,
    ) : TwitchOAuthUiState
    data class Error(val message: String) : TwitchOAuthUiState
}

internal data class OAuthLoginCallbacks(
    val onStartTwitchQrLogin: () -> Unit = {},
    val onCancelTwitchQrLogin: () -> Unit = {},
    val onImportTwitchFollows: () -> Unit = {},
    val onDisconnectTwitch: () -> Unit = {},
    val onOpenCompanionOAuth: () -> Unit = {},
    val onStartKickQrLogin: () -> Unit = {},
    val onStartVkQrLogin: () -> Unit = {},
    val onDisconnectKick: () -> Unit = {},
    val onDisconnectVk: () -> Unit = {},
)

@Composable
internal fun OAuthLoginCard(
    oauthState: TwitchOAuthUiState,
    savedTwitchUsername: String?,
    savedKickUsername: String? = null,
    savedVkUsername: String? = null,
    customTwitchClientIdConfigured: Boolean = false,
    callbacks: OAuthLoginCallbacks,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = "Аккаунты Twitch / Kick / VK Видео Live",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "Импорт подписок, чат от своего ника и статус Twitch Turbo",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OAuthHeaderActionButton(
                oauthState = oauthState,
                savedTwitchUsername = savedTwitchUsername,
                callbacks = callbacks,
            )
        }

        OAuthStateDetails(
            oauthState = oauthState,
            savedTwitchUsername = savedTwitchUsername,
            callbacks = callbacks,
        )

        if (customTwitchClientIdConfigured && !savedTwitchUsername.isNullOrBlank()) {
            Text(
                text = "⚠ Используется кастомный Twitch Client-ID: чат и подписки работают, " +
                    "но видеопоток GQL может открываться анонимно (без статуса Turbo).",
                color = Color(0xFFFFB74D),
                fontSize = 12.sp,
            )
        }

        KickAndVkOAuthStatusRow(
            savedKickUsername = savedKickUsername,
            savedVkUsername = savedVkUsername,
            callbacks = callbacks,
        )
    }
}

@Composable
private fun KickAndVkOAuthStatusRow(
    savedKickUsername: String?,
    savedVkUsername: String?,
    callbacks: OAuthLoginCallbacks,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val kickLabel = formatConnectedAccountLabel("Kick", savedKickUsername, withAtPrefix = true)
        val vkLabel = formatConnectedAccountLabel("VK Видео Live", savedVkUsername, withAtPrefix = false)
        Text(
            text = "$kickLabel  •  $vkLabel",
            color = if (!savedKickUsername.isNullOrBlank() || !savedVkUsername.isNullOrBlank()) {
                Color(0xFF53FC18)
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (savedVkUsername.isNullOrBlank()) {
                Button(onClick = callbacks.onStartVkQrLogin) { Text(text = "Войти VK (QR)") }
            } else {
                Button(onClick = callbacks.onDisconnectVk) { Text(text = "Выйти VK") }
            }
            if (savedKickUsername.isNullOrBlank()) {
                Button(onClick = callbacks.onStartKickQrLogin) { Text(text = "Войти Kick (QR)") }
            } else {
                Button(onClick = callbacks.onDisconnectKick) { Text(text = "Выйти Kick") }
            }
            Button(onClick = callbacks.onOpenCompanionOAuth) {
                Text(text = "Настроить через QR-Компаньон")
            }
        }
    }
}

@Composable
private fun OAuthHeaderActionButton(
    oauthState: TwitchOAuthUiState,
    savedTwitchUsername: String?,
    callbacks: OAuthLoginCallbacks,
) {
    when (oauthState) {
        is TwitchOAuthUiState.WaitingForUser,
        is TwitchOAuthUiState.WaitingForDirectQr,
        -> {
            Button(onClick = callbacks.onCancelTwitchQrLogin) { Text(text = "Отмена") }
        }
        is TwitchOAuthUiState.RequestingCode,
        is TwitchOAuthUiState.ImportingFollows,
        -> {
            Button(onClick = callbacks.onCancelTwitchQrLogin) { Text(text = "Загрузка...") }
        }
        else -> {
            if (!savedTwitchUsername.isNullOrBlank()) {
                Button(onClick = callbacks.onImportTwitchFollows) { Text(text = "Импорт подписок") }
            } else {
                Button(onClick = callbacks.onStartTwitchQrLogin) { Text(text = "Войти Twitch (QR)") }
            }
        }
    }
}

@Composable
private fun OAuthStateDetails(
    oauthState: TwitchOAuthUiState,
    savedTwitchUsername: String?,
    callbacks: OAuthLoginCallbacks,
) {
    when (oauthState) {
        is TwitchOAuthUiState.WaitingForUser -> OAuthWaitingForUserQrRow(oauthState)
        is TwitchOAuthUiState.WaitingForDirectQr -> OAuthWaitingForDirectQrRow(oauthState)
        is TwitchOAuthUiState.ImportingFollows -> {
            Text(
                text = "Аккаунт @${oauthState.username} подключён • импорт подписок...",
                color = MaterialTheme.colorScheme.primary,
                fontSize = 14.sp,
            )
        }
        is TwitchOAuthUiState.Connected -> {
            val suffix = oauthState.importedCount?.let { " • импортировано подписок: $it" }.orEmpty()
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "✓ Подключён @${oauthState.username}$suffix",
                    color = Color(0xFF53FC18),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Button(onClick = callbacks.onDisconnectTwitch) { Text(text = "Выйти") }
            }
        }
        is TwitchOAuthUiState.Error -> {
            Text(text = "Ошибка: ${oauthState.message}", color = Color(0xFFFF6B6B), fontSize = 13.sp)
        }
        else -> {
            if (!savedTwitchUsername.isNullOrBlank()) {
                val twitchDisplay = formatConnectedAccountLabel("Twitch", savedTwitchUsername, withAtPrefix = true)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = twitchDisplay,
                        color = Color(0xFF53FC18),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Button(onClick = callbacks.onDisconnectTwitch) { Text(text = "Выйти") }
                }
            }
        }
    }
}

@Composable
private fun OAuthWaitingForUserQrRow(oauthState: TwitchOAuthUiState.WaitingForUser) {
    var qrFocused by remember { mutableStateOf(false) }
    val borderColor = if (qrFocused) MaterialTheme.colorScheme.primary else Color(0x22FFFFFF)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0x33000000), RoundedCornerShape(10.dp))
            .border(width = 2.dp, color = borderColor, shape = RoundedCornerShape(10.dp))
            .onFocusChanged { qrFocused = it.isFocused }
            .focusable()
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        QrCodeView(matrix = oauthState.qrMatrix, sizeDp = 144.dp)
        Spacer(modifier = Modifier.width(16.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "1. Отсканируйте QR или откройте:",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
            )
            Text(
                text = oauthState.verificationUri,
                color = MaterialTheme.colorScheme.primary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "2. Введите код активации:",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
            )
            Text(
                text = oauthState.userCode,
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

@Composable
private fun OAuthWaitingForDirectQrRow(oauthState: TwitchOAuthUiState.WaitingForDirectQr) {
    var qrFocused by remember { mutableStateOf(false) }
    val borderColor = if (qrFocused) MaterialTheme.colorScheme.primary else Color(0x22FFFFFF)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0x33000000), RoundedCornerShape(10.dp))
            .border(width = 2.dp, color = borderColor, shape = RoundedCornerShape(10.dp))
            .onFocusChanged { qrFocused = it.isFocused }
            .focusable()
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        QrCodeView(matrix = oauthState.qrMatrix, sizeDp = 148.dp)
        Spacer(modifier = Modifier.width(16.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = "Вход в ${oauthState.platform.displayName} по QR-коду",
                color = MaterialTheme.colorScheme.primary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "1. Наведите камеру телефона (в одной Wi-Fi сети с ТВ) на QR-код.",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 13.sp,
            )
            Text(
                text = "2. Нажмите «Разрешить» — аккаунт и подписки подключатся автоматически.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
            )
        }
    }
}

private fun formatConnectedAccountLabel(
    platformLabel: String,
    username: String?,
    withAtPrefix: Boolean,
): String {
    if (username.isNullOrBlank()) return "$platformLabel: не подключён"
    if (username == StreamHubViewModel.CONNECTED_NO_USERNAME_LABEL) return "✓ $platformLabel: подключён"
    val formatted = if (withAtPrefix) "@$username" else username
    return "✓ $platformLabel: $formatted"
}
