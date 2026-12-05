package tv.streamhub.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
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
)

@Composable
internal fun OAuthLoginCard(
    oauthState: TwitchOAuthUiState,
    savedTwitchUsername: String?,
    callbacks: OAuthLoginCallbacks,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(14.dp))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Вход в Twitch по QR / коду (OAuth Device Flow)",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Автоимпорт подписок в Избранное и отправка сообщений в чат без ручного ввода токена",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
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
    }
}

@Composable
private fun OAuthHeaderActionButton(
    oauthState: TwitchOAuthUiState,
    savedTwitchUsername: String?,
    callbacks: OAuthLoginCallbacks,
) {
    when (oauthState) {
        is TwitchOAuthUiState.WaitingForUser -> {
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
                Button(onClick = callbacks.onStartTwitchQrLogin) { Text(text = "Войти по QR-коду") }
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
        is TwitchOAuthUiState.WaitingForUser -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                QrCodeView(matrix = oauthState.qrMatrix)
                Spacer(modifier = Modifier.width(20.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "1. Отсканируйте QR или откройте:",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                    )
                    Text(
                        text = oauthState.verificationUri,
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "2. Введите код активации:",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                    )
                    Text(
                        text = oauthState.userCode,
                        color = Color.White,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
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
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Подключён Twitch: @$savedTwitchUsername",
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
