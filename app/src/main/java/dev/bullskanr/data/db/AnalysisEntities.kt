package dev.bullskanr.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

// (symbol, createdAt) serves a stock's verdict history; (symbol, id) serves latest signal per symbol.
@Entity(tableName = "signals", indices = [Index("symbol", "createdAt"), Index("createdAt"), Index("symbol", "id")])
data class SignalEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val symbol: String,
    val createdAt: Long,
    val action: String,
    val outlook: String,
    val score: Double,
    val confidence: Double,
    val fundScore: Double,
    val newsScore: Double,
    val insiderScore: Double,
    val ownershipScore: Double,
    /** JSON object: {"fundamentals":[..],"news":[..],"insider":[..],"ownership":[..],"macro":[..],"regime":[..],"notes":[..]} */
    val reasonsJson: String,
    val price: Double?,
    val macroScore: Double = 0.0,
    val regimeScore: Double = 0.0,
    /** Share of in-window stories read by the model. */
    val newsCoverage: Double = 1.0,
    val configVersion: String = "",
)

@Entity(tableName = "runs")
data class RunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    val finishedAt: Long? = null,
    val trigger: String,
    val status: String,
    val log: String = "",
)
