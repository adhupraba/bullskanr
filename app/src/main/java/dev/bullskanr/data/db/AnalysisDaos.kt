package dev.bullskanr.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface SignalDao {
    @Insert
    suspend fun insert(s: SignalEntity): Long

    @Insert
    suspend fun insertAll(rows: List<SignalEntity>)

    /** The newest two signals, newest first (the latest verdict and the one before it). */
    @Query("SELECT * FROM signals WHERE symbol = :symbol ORDER BY createdAt DESC, id DESC LIMIT 2")
    suspend fun latestTwo(symbol: String): List<SignalEntity>

    @Update
    suspend fun updateAll(rows: List<SignalEntity>)

    @Query("SELECT * FROM signals WHERE symbol = :symbol ORDER BY id DESC LIMIT 1")
    fun observeLatestFor(symbol: String): Flow<SignalEntity?>

    /** Latest signal per symbol. */
    @Query("SELECT * FROM signals WHERE id IN (SELECT MAX(id) FROM signals GROUP BY symbol)")
    fun observeLatest(): Flow<List<SignalEntity>>

    @Query("SELECT * FROM signals WHERE createdAt >= :since ORDER BY createdAt DESC")
    fun observeSince(since: Long): Flow<List<SignalEntity>>

    @Query("SELECT * FROM signals WHERE symbol = :symbol ORDER BY createdAt DESC LIMIT 20")
    fun observeHistory(symbol: String): Flow<List<SignalEntity>>

    /** Forgets a stock's verdict history (when it is removed from the watchlist). */
    @Query("DELETE FROM signals WHERE symbol = :symbol")
    suspend fun deleteFor(symbol: String)
}

/** Lightweight projection of [RunEntity] omitting the multi-KB [RunEntity.log] column. */
data class RunSummary(
    val id: Long,
    val startedAt: Long,
    val finishedAt: Long?,
    val trigger: String,
    val status: String,
)

@Dao
interface RunDao {
    @Insert
    suspend fun insert(r: RunEntity): Long

    @Query("UPDATE runs SET finishedAt = :finishedAt, status = :status, log = :log WHERE id = :id")
    suspend fun finish(
        id: Long,
        finishedAt: Long,
        status: String,
        log: String,
    )

    @Query("SELECT * FROM runs ORDER BY startedAt DESC LIMIT :keep")
    fun observeRecent(keep: Int = KEEP_RUNS): Flow<List<RunEntity>>

    /** When the latest full analysis that ended without an error finished, or null before the first (UI-07). */
    @Query(
        "SELECT COALESCE(finishedAt, startedAt) FROM runs WHERE status LIKE 'OK%' AND `trigger` LIKE '%full' ORDER BY startedAt DESC LIMIT 1",
    )
    fun observeLatestFullOkAt(): Flow<Long?>

    /** Status of the latest full analysis ("OK · …", "FAILED: …", "CANCELLED", …), or null before the first. */
    @Query("SELECT status FROM runs WHERE `trigger` LIKE '%full' ORDER BY startedAt DESC LIMIT 1")
    fun observeLatestFullStatus(): Flow<String?>

    /**
     * Rows still "RUNNING" from before this process started ([beforeMillis]) were killed (app update, force-stop, reboot).
     * finishedAt stays empty: when it actually stopped is unknown, so no duration is shown.
     */
    @Query("UPDATE runs SET status = :status WHERE status = 'RUNNING' AND startedAt < :beforeMillis")
    suspend fun markInterrupted(
        beforeMillis: Long,
        status: String = "Interrupted (the app was updated or closed)",
    )

    /** Latest full run start time, ignoring background catch-up and watch runs. */
    @Query("SELECT MAX(startedAt) FROM runs WHERE trigger NOT LIKE '%catch_up%' AND trigger NOT LIKE '%watch%'")
    suspend fun latestFullStartedAt(): Long?

    @Query("DELETE FROM runs WHERE id = :id")
    suspend fun delete(id: Long)

    /** Latest run whose trigger contains [pattern] (e.g. "catch_up", "watch"), without loading its log. */
    @Query(
        "SELECT id, startedAt, finishedAt, trigger, status FROM runs WHERE trigger LIKE '%' || :pattern || '%' ORDER BY startedAt DESC LIMIT 1",
    )
    fun observeLatestSummary(pattern: String): Flow<RunSummary?>

    /** Deletes all but the newest [keep] run logs. */
    @Query("DELETE FROM runs WHERE id NOT IN (SELECT id FROM runs ORDER BY startedAt DESC, id DESC LIMIT :keep)")
    suspend fun prune(keep: Int = KEEP_RUNS)

    companion object {
        /** Run logs kept on the phone (Schedule → Recent runs). */
        const val KEEP_RUNS = 15
    }
}
