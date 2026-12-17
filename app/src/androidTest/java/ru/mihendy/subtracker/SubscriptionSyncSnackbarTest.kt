package ru.mihendy.subtracker

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SubscriptionSyncSnackbarTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun networkErrorIsNotShownAgainAfterActivityRecreation() {
        val message = compose.activity.getString(R.string.list_sync_failed)
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty()
        }

        // Повторяем пересоздание Activity, происходящее при смене конфигурации.
        compose.activityRule.scenario.recreate()

        compose.onNodeWithText(compose.activity.getString(R.string.list_title)).assertExists()
        compose.onNodeWithText(message).assertDoesNotExist()
    }
}
