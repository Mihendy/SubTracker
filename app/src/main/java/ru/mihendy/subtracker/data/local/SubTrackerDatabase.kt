package ru.mihendy.subtracker.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow
import ru.mihendy.subtracker.data.*
import java.time.LocalDate
import java.util.Currency

@Entity(tableName = "subscriptions")
data class SubscriptionEntity(
    @PrimaryKey val uid: String,
    val name: String,
    val amount: String,
    val currency: String,
    val period: String,
    val nextPaymentDate: Long,
    val importance: String,
    val color: Int?,
    val endDate: Long?,
    val isActive: Boolean,
    val note: String?,
    val position: Int,
) {
    fun domain() = Subscription(
        SubscriptionId(uid), name, Money(amount.toBigDecimal(), Currency.getInstance(currency)),
        BillingPeriod.valueOf(period), LocalDate.ofEpochDay(nextPaymentDate),
        Importance.valueOf(importance), color, endDate?.let(LocalDate::ofEpochDay), isActive, note,
    )
}

fun Subscription.entity(position: Int) = SubscriptionEntity(
    uid.value, name, price.amount.toString(), price.currency.currencyCode,
    period.name, nextPaymentDate.toEpochDay(), importance.name, color,
    endDate?.toEpochDay(), isActive, note, position,
)

@Entity(tableName = "pending_changes")
data class PendingChangeEntity(
    @PrimaryKey val sequenceId: Long,
    val subscriptionId: String,
    val payload: String?,
    val changedAt: Long,
)

@Entity(tableName = "sync_metadata")
data class SyncMetadataEntity(val owner: String?, val lastChange: Long, @PrimaryKey val id: Int = 1)

@Dao
interface SubscriptionDao {
    @Query("SELECT * FROM subscriptions ORDER BY position")
    fun observe(): Flow<List<SubscriptionEntity>>

    @Query("SELECT * FROM subscriptions ORDER BY position")
    suspend fun all(): List<SubscriptionEntity>

    @Query("SELECT * FROM subscriptions WHERE uid = :id")
    suspend fun get(id: String): SubscriptionEntity?

    @Upsert suspend fun save(item: SubscriptionEntity)
    @Upsert suspend fun save(items: List<SubscriptionEntity>)
    @Query("DELETE FROM subscriptions WHERE uid = :id")
    suspend fun delete(id: String)
}

@Dao
interface PendingChangeDao {
    @Query("SELECT * FROM pending_changes ORDER BY sequenceId")
    suspend fun all(): List<PendingChangeEntity>

    @Insert suspend fun insert(items: List<PendingChangeEntity>)
    @Query("DELETE FROM pending_changes") suspend fun clear()
}

@Dao
interface SyncMetadataDao {
    @Query("SELECT * FROM sync_metadata WHERE id = 1")
    suspend fun get(): SyncMetadataEntity?

    @Upsert suspend fun save(metadata: SyncMetadataEntity)
}

@Database(
    entities = [SubscriptionEntity::class, PendingChangeEntity::class, SyncMetadataEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class SubTrackerDatabase : RoomDatabase() {
    abstract fun subscriptions(): SubscriptionDao
    abstract fun pending(): PendingChangeDao
    abstract fun metadata(): SyncMetadataDao
}
