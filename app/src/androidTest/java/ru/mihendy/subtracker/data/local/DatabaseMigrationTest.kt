package ru.mihendy.subtracker.data.local

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class DatabaseMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        SubTrackerDatabase::class.java
    )

    @Test
    fun migrationConvertsIsoDatesAndPreservesSubscriptionData() {
        val databaseName = "migration-test.db"
        helper.createDatabase(databaseName, 1).use { db ->
            db.execSQL("INSERT INTO sync_metadata (id, owner, lastChange) VALUES (1, 'user', 42)")
            db.execSQL("INSERT INTO pending_changes VALUES (0, 'deleted', NULL, 42)")
            db.execSQL(
                """
                INSERT INTO subscriptions (
                    uid, name, amount, currency, period, nextPaymentDate,
                    importance, color, endDate, isActive, note, position
                ) VALUES
                    ('a', 'Music', '1.20', 'USD', 'MONTHLY', '2024-02-29',
                     'ESSENTIAL', -1, '2025-03-01', 1, 'test', 7),
                    ('b', 'Books', '0', 'RUB', 'YEARLY', '1969-12-31',
                     'OPTIONAL', NULL, NULL, 0, NULL, 8)
                """.trimIndent()
            )
        }

        helper.runMigrationsAndValidate(databaseName, 2, true, MIGRATION_1_2).use { db ->
            db.query("SELECT owner, lastChange FROM sync_metadata").use {
                assertTrue(it.moveToFirst())
                assertEquals("user", it.getString(0))
                assertEquals(42L, it.getLong(1))
            }
            db.query("SELECT subscriptionId, payload FROM pending_changes").use {
                assertTrue(it.moveToFirst())
                assertEquals("deleted", it.getString(0))
                assertTrue(it.isNull(1))
            }
            db.query("SELECT * FROM subscriptions ORDER BY position").use { rows ->
                assertEquals(2, rows.count)
                assertTrue(rows.moveToFirst())
                assertEquals("a", rows.getString(0))
                assertEquals("Music", rows.getString(1))
                assertEquals("1.20", rows.getString(2))
                assertEquals("USD", rows.getString(3))
                assertEquals("MONTHLY", rows.getString(4))
                assertEquals(LocalDate.of(2024, 2, 29).toEpochDay(), rows.getLong(5))
                assertEquals("ESSENTIAL", rows.getString(6))
                assertEquals(-1, rows.getInt(7))
                assertEquals(LocalDate.of(2025, 3, 1).toEpochDay(), rows.getLong(8))
                assertEquals(1, rows.getInt(9))
                assertEquals("test", rows.getString(10))
                assertEquals(7, rows.getInt(11))

                assertTrue(rows.moveToNext())
                assertEquals("b", rows.getString(0))
                assertEquals(-1L, rows.getLong(5))
                assertTrue(rows.isNull(7))
                assertTrue(rows.isNull(8))
                assertEquals(0, rows.getInt(9))
                assertTrue(rows.isNull(10))
                assertEquals(8, rows.getInt(11))
            }
        }
    }
}
