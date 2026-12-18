package ru.mihendy.subtracker.ui.list

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yandex.authsdk.YandexAuthLoginOptions
import com.yandex.authsdk.YandexAuthOptions
import com.yandex.authsdk.YandexAuthResult
import com.yandex.authsdk.YandexAuthSdk
import com.yandex.authsdk.internal.strategy.LoginType
import ru.mihendy.subtracker.BuildConfig
import ru.mihendy.subtracker.R
import ru.mihendy.subtracker.data.SyncCredentials
import ru.mihendy.subtracker.data.SyncState
import ru.mihendy.subtracker.data.SyncStatus

@Composable
internal fun SyncSettings(
    state: SyncState,
    onConnect: (SyncCredentials) -> Unit,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit,
) {
    val status = state.status
    val message = when (status) {
        SyncStatus.Offline -> R.string.sync_offline
        SyncStatus.Syncing -> R.string.sync_busy
        SyncStatus.Synced -> R.string.sync_done
        SyncStatus.Retrying -> R.string.sync_retrying
        SyncStatus.Unauthorized -> R.string.sync_unauthorized
        SyncStatus.CloudDenied -> R.string.sync_cloud_denied
        SyncStatus.AccountMismatch -> R.string.sync_account_mismatch
        SyncStatus.Failed -> R.string.sync_failed
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sync_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                state.login?.let { login ->
                    Text(login, style = MaterialTheme.typography.titleMedium)
                }
                Text(
                    text = stringResource(message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (status == SyncStatus.Offline) YandexLogin(onConnect)
                if (status == SyncStatus.Syncing) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        dismissButton = {
            if (status != SyncStatus.Offline) {
                TextButton(onClick = onDisconnect) {
                    Text(stringResource(R.string.sync_disconnect), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.sync_close)) }
        },
    )
}

@Composable
private fun YandexLogin(onConnect: (SyncCredentials) -> Unit) {
    if (!BuildConfig.SYNC_ENABLED) {
        Text(stringResource(R.string.sync_yandex_setup), style = MaterialTheme.typography.bodySmall)
        return
    }

    val context = LocalContext.current
    val sdk = remember(context) { YandexAuthSdk.create(YandexAuthOptions(context)) }
    var failed by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(sdk.contract) { result ->
        when (result) {
            is YandexAuthResult.Success -> onConnect(SyncCredentials("OAuth", result.token.value))
            is YandexAuthResult.Failure -> failed = true
            YandexAuthResult.Cancelled -> Unit
        }
    }
    Button(
        onClick = {
            failed = false
            // На API 37 ChromeTabLoginActivity может завершиться до возврата из Chrome.
            launcher.launch(YandexAuthLoginOptions(loginType = LoginType.WEBVIEW))
        },
        modifier = Modifier.fillMaxWidth().height(56.dp),
        contentPadding = PaddingValues(horizontal = 24.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color.Black),
    ) {
        Image(
            painter = painterResource(R.drawable.ic_yandex_login),
            contentDescription = stringResource(R.string.sync_yandex),
        )
    }
    if (failed) {
        Text(stringResource(R.string.sync_yandex_failed), color = MaterialTheme.colorScheme.error)
    }
}
