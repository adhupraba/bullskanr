package dev.bullskanr.data.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/** The app's single Room database. Every schema change needs a migration; schemas are exported to app/schemas. */
@Database(
    entities = [
        SymbolEntity::class, StockEntity::class, HoldingEntity::class, ItemEntity::class, StoryEntity::class,
        InsiderTradeEntity::class, FinancialEntity::class, FetchedFilingEntity::class,
        OwnershipEntity::class, PriceEntity::class, SignalEntity::class, RunEntity::class,
        PriceHistoryEntity::class, IndexHistoryEntity::class, FlowEntity::class,
    ],
    version = 7,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 3, to = 4),
        // v5: composite indices for per-stock queries (stories, signals, insider trades).
        AutoMigration(from = 4, to = 5),
        // v6: (symbol, id) index on signals for latest-per-symbol queries.
        AutoMigration(from = 5, to = 6),
        // v7: track whether the user explicitly chose a stock's sector.
        AutoMigration(from = 6, to = 7),
    ],
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun symbols(): SymbolDao

    abstract fun stocks(): StockDao

    abstract fun holdings(): HoldingDao

    abstract fun items(): ItemDao

    abstract fun insider(): InsiderDao

    abstract fun financials(): FinancialDao

    abstract fun ownership(): OwnershipDao

    abstract fun prices(): PriceDao

    abstract fun signals(): SignalDao

    abstract fun runs(): RunDao

    abstract fun stories(): StoryDao

    abstract fun market(): MarketDao

    companion object {
        fun build(context: Context): AppDatabase =
            Room
                .databaseBuilder(context, AppDatabase::class.java, "bullskanr.db")
                // Versions 1–2 were pre-release test builds (no user data worth keeping).
                // From v3 on, schemas are exported (app/schemas) and every change needs a real migration.
                .fallbackToDestructiveMigrationFrom(dropAllTables = true, 1, 2)
                .build()
    }
}
