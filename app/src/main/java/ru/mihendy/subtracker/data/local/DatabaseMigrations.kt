package ru.mihendy.subtracker.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.time.LocalDate

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE subscriptions_new (
                uid TEXT NOT NULL PRIMARY KEY,
                name TEXT NOT NULL,
                amount TEXT NOT NULL,
                currency TEXT NOT NULL,
                period TEXT NOT NULL,
                nextPaymentDate INTEGER NOT NULL,
                importance TEXT NOT NULL,
                color INTEGER,
                endDate INTEGER,
                isActive INTEGER NOT NULL,
                note TEXT,
                position INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.query("SELECT uid, nextPaymentDate, endDate FROM subscriptions").use { rows ->
            while (rows.moveToNext()) {
                val nextPayment = LocalDate.parse(rows.getString(1)).toEpochDay()
                val end = if (rows.isNull(2)) null else LocalDate.parse(rows.getString(2)).toEpochDay()
                db.execSQL(
                    """
                    INSERT INTO subscriptions_new
                    SELECT uid, name, amount, currency, period, ?, importance, color, ?,
                           isActive, note, position
                    FROM subscriptions WHERE uid = ?
                    """.trimIndent(),
                    arrayOf<Any?>(nextPayment, end, rows.getString(0))
                )
            }
        }
        db.execSQL("DROP TABLE subscriptions")
        db.execSQL("ALTER TABLE subscriptions_new RENAME TO subscriptions")
    }
}
