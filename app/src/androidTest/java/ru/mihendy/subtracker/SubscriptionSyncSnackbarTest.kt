package ru.mihendy.subtracker

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.mihendy.subtracker.data.EncryptedCredentialStore
import ru.mihendy.subtracker.data.SyncCredentials
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class SubscriptionSyncSnackbarTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun networkErrorIsNotShownAgainAfterActivityRecreation() {
        val message = compose.activity.getString(R.string.list_sync_failed)
        (compose.activity.application as SubTrackerApp).graph.repository.returnSyncError()
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty()
        }

        // Повторяем пересоздание Activity, происходящее при смене конфигурации.
        compose.activityRule.scenario.recreate()

        compose.onNodeWithText(compose.activity.getString(R.string.list_title)).assertExists()
        compose.onNodeWithText(message).assertDoesNotExist()
    }

    @Test
    fun encryptedStoreSurvivesReopeningAndRemovesTokenOnDisconnect() {
        val dir = Files.createTempDirectory(compose.activity.cacheDir.toPath(), "sync-test").toFile()
        try {
            val value = SyncCredentials("OAuth", "test-token-for-keystore", "test.user")
            EncryptedCredentialStore(dir).write(value)
            assertFalse(dir.listFiles().orEmpty().single().readText().contains(value.token))
            val reopened = EncryptedCredentialStore(dir)
            assertEquals(value, reopened.read())
            assertFalse(dir.listFiles().orEmpty().single().readText().contains("test.user"))
            reopened.write(value.copy(login = null))
            assertEquals(value.copy(login = null), reopened.read())
            reopened.write(null)
            assertNull(reopened.read())
        } finally {
            dir.deleteRecursively()
        }
    }
}
