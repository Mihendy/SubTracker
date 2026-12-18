package ru.mihendy.subtracker

import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import org.junit.Test
import ru.mihendy.subtracker.data.SyncState
import ru.mihendy.subtracker.data.SyncStatus
import ru.mihendy.subtracker.ui.list.SubscriptionListScreen
import ru.mihendy.subtracker.ui.list.SubscriptionListState
import ru.mihendy.subtracker.ui.list.SyncSettings
import ru.mihendy.subtracker.ui.theme.SubTrackerTheme

class SyncSettingsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun text(id: Int) = compose.onNodeWithText(compose.activity.getString(id))

    @Test
    fun loginButtonOnlyAppearsAfterSignOut() {
        compose.setContent {
            var state by remember { mutableStateOf(SyncState(SyncStatus.CloudDenied, "test.user")) }
            SubTrackerTheme {
                SyncSettings(
                    state = state,
                    onConnect = {},
                    onDisconnect = { state = SyncState(SyncStatus.Offline) },
                    onDismiss = {},
                )
            }
        }
        text(R.string.sync_cloud_denied).assertExists()
        compose.onNodeWithText("test.user").assertExists()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.sync_yandex))
            .assertDoesNotExist()
        text(R.string.sync_close).assertIsEnabled()
        text(R.string.sync_disconnect).performClick()
        text(R.string.sync_disconnect).assertDoesNotExist()
        compose.onNodeWithText("test.user").assertDoesNotExist()
        text(R.string.sync_offline).assertExists()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        if (BuildConfig.SYNC_ENABLED) {
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.sync_yandex))
                .performScrollTo().assertIsEnabled()
        } else {
            text(R.string.sync_yandex_setup).assertExists()
        }
    }

    @Test
    fun listOpensAccountDialogAndCloseKeepsSession() {
        compose.setContent {
            var open by remember { mutableStateOf(false) }
            SubTrackerTheme {
                SubscriptionListScreen(
                    state = SubscriptionListState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = {},
                    onOpenSync = { open = true },
                )
                if (open) {
                    SyncSettings(
                        state = SyncState(SyncStatus.Synced, "test.user"),
                        onConnect = {},
                        onDisconnect = { error("Неожиданный выход") },
                        onDismiss = { open = false },
                    )
                }
            }
        }
        text(R.string.sync_title).performClick()
        compose.onNodeWithText("test.user").assertExists()
        text(R.string.sync_done).assertExists()
        text(R.string.sync_disconnect).assertIsEnabled()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.sync_yandex))
            .assertDoesNotExist()
        text(R.string.sync_close).performClick()
        text(R.string.sync_title).assertExists()
        compose.onNodeWithText("test.user").assertDoesNotExist()
    }
}
