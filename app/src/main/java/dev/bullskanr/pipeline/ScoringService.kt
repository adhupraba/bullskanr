package dev.bullskanr.pipeline

import androidx.room.withTransaction
import dev.bullskanr.data.db.AppDatabase
import dev.bullskanr.data.db.MACRO_SYMBOL
import dev.bullskanr.data.db.MacroStoryFields
import dev.bullskanr.data.db.SignalEntity
import dev.bullskanr.data.db.StoryEntity
import dev.bullskanr.data.db.countsInAnalysis
import dev.bullskanr.domain.Action
import dev.bullskanr.domain.Holding
import dev.bullskanr.domain.InsiderTrade
import dev.bullskanr.domain.OwnershipPoint
import dev.bullskanr.domain.QuarterFacts
import dev.bullskanr.domain.engine.Horizon
import dev.bullskanr.domain.engine.MarketSnapshot
import dev.bullskanr.domain.engine.ScoringConfig
import dev.bullskanr.domain.engine.SignalEngine
import dev.bullskanr.domain.engine.SignalResult
import dev.bullskanr.domain.engine.StockSnapshot
import dev.bullskanr.domain.engine.StoryInput
import dev.bullskanr.domain.macro.MacroFactor
import dev.bullskanr.domain.macro.MacroShock
import dev.bullskanr.domain.macro.Persistence
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import kotlin.math.abs

data class ScoredStock(
    val signal: SignalEntity,
    val previousAction: String?,
    val result: SignalResult,
    /** Scoring config version of the previous verdict, to explain changes that come from new rules. */
    val previousConfig: String? = null,
)

/** An event the user should hear about now (breaking macro shock or big company story hitting a holding). */
data class Alert(
    val symbol: String,
    val text: String,
)

class ScoringService(
    private val db: AppDatabase,
    private val market: MarketData,
    private val config: ScoringConfig,
) {
    private val day = 86_400_000L

    companion object {
        internal const val ALERT_MAX_AGE_MS = 48 * 3_600_000L

        /** Alerts fire only for recently discovered stories so catch-up doesn't resurface old news. */
        internal fun isAlertFresh(
            firstSeen: Long,
            nowMillis: Long,
        ): Boolean = nowMillis - firstSeen in 0..ALERT_MAX_AGE_MS

        fun macroShocks(stories: List<StoryEntity>): List<MacroShock> = stories.flatMap(::parseMacroShocks)

        /** Parses stored macro factor moves for any [MacroStoryFields] (full [StoryEntity] or UI summary projection). */
        fun parseMacroShocks(story: MacroStoryFields): List<MacroShock> {
            val arr = runCatching { Json.parseToJsonElement(story.factorsJson ?: "[]") as JsonArray }.getOrNull() ?: return emptyList()
            val outlet = StoryStore.outletName(story.source)
            val persist = if (story.persistence == Persistence.LASTING.name) Persistence.LASTING else Persistence.TRANSIENT
            return arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val factor = (o["factor"] as? JsonPrimitive)?.content?.let(MacroFactor::fromWire) ?: return@mapNotNull null
                MacroShock(
                    publishedAt = story.firstSeen,
                    factor = factor,
                    direction = o["direction"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null,
                    magnitude = o["magnitude"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null,
                    credibility = story.credibility ?: 0.5,
                    indiaRelevance = story.indiaRelevance ?: 0.0,
                    persistence = persist,
                    sectors = (o["sectors"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                    title = story.title,
                    source = outlet,
                )
            }
        }
    }

    suspend fun marketSnapshot(
        today: LocalDate,
        now: Long,
    ): MarketSnapshot {
        val prices = db.prices().all().associateBy { it.symbol }
        // A holding without a price yet counts at its buy price, not as zero, or the others look overweight (SCORE-12).
        val value = db.holdings().all().sumOf { h -> (prices[h.symbol]?.close ?: h.avgPrice) * h.qty }
        return MarketSnapshot(
            macroShocks = macroShocks(db.stories().macroTaggedSince(now - config.newsWindowDays * day).filter { it.countsInAnalysis() }),
            regime = market.regimeInputs(today),
            portfolioValue = value,
        )
    }

    /**
     * Scores every tracked stock (or only [onlySymbols] so stocks added mid-run aren't scored before their data is
     * fetched) and stores one new signal each (an analysis run).
     *
     * With [refreshLatest] (after the user edits a holding, horizon or sector) it instead re-evaluates each stock's
     * latest verdict in place from the same stored data: stocks never analysed are skipped (no verdict is invented
     * for a stock whose data hasn't been fetched), the row keeps its id and time, and the verdict before it drives
     * hysteresis (the row being replaced must not hold itself in place). The verdict history keeps one entry per run.
     */
    suspend fun scoreAll(
        today: LocalDate,
        now: Long,
        refreshLatest: Boolean = false,
        onlySymbols: Set<String>? = null,
    ): List<ScoredStock> {
        val stocks =
            db.stocks().all().let { all ->
                if (onlySymbols != null) all.filter { it.symbol in onlySymbols } else all
            }
        val holdings = db.holdings().all().associateBy { it.symbol }
        val prices = db.prices().all().associateBy { it.symbol }
        val mkt = marketSnapshot(today, now)
        val scored =
            stocks.mapNotNull { stock ->
                val sym = stock.symbol
                val recent = db.signals().latestTwo(sym)
                if (refreshLatest && recent.isEmpty()) return@mapNotNull null
                val previous = if (refreshLatest) recent.getOrNull(1) else recent.firstOrNull()
                val fin = db.financials().forSymbol(sym)
                val basis = if (fin.any { it.consolidated }) fin.filter { it.consolidated } else fin
                val snap =
                    StockSnapshot(
                        symbol = sym,
                        sector = stock.sector,
                        horizon = runCatching { Horizon.valueOf(stock.horizon) }.getOrDefault(Horizon.LONG),
                        holding = holdings[sym]?.let { Holding(it.qty, it.avgPrice, it.buyDate?.let(LocalDate::parse)) },
                        price = prices[sym]?.close,
                        priceHistory = market.priceHistory(sym, today),
                        quarters =
                            basis.map {
                                QuarterFacts(
                                    LocalDate.parse(it.periodStart),
                                    LocalDate.parse(it.periodEnd),
                                    it.consolidated,
                                    it.revenue,
                                    it.profit,
                                    it.eps,
                                )
                            },
                        stories =
                            db.stories().forSymbolSince(sym, now - config.newsWindowDays * day).map { s ->
                                StoryInput(
                                    // First sighting: later articles about the same story don't make it new again (SCORE-04).
                                    s.firstSeen,
                                    s.title,
                                    StoryStore.outletName(s.source),
                                    s.coverage,
                                    s.taggedAt != null,
                                    s.sentiment,
                                    s.materiality,
                                    s.credibility,
                                    read = s.taggedBy == "llm" || s.taggedBy == "rule",
                                    counts = s.countsInAnalysis(),
                                )
                            },
                        insider =
                            db.insider().forSymbol(sym).map {
                                InsiderTrade(it.date, it.person, it.category, it.mode, it.securityType, it.buyValue, it.sellValue)
                            },
                        ownership =
                            db
                                .ownership()
                                .forSymbol(
                                    sym,
                                ).map { OwnershipPoint(LocalDate.parse(it.date), it.promoterPct, it.pledgedPctOfPromoter) },
                        previousAction = Action.of(previous?.action),
                    )
                val r = SignalEngine.compute(snap, mkt, config, today, now)
                val fresh = toEntity(r, now, prices[sym]?.close)
                val entity = if (refreshLatest) fresh.copy(id = recent.first().id, createdAt = recent.first().createdAt) else fresh
                ScoredStock(entity, previous?.action, r, previous?.configVersion)
            }
        db.withTransaction {
            if (refreshLatest) db.signals().updateAll(scored.map { it.signal }) else db.signals().insertAll(scored.map { it.signal })
        }
        return scored
    }

    private fun toEntity(
        r: SignalResult,
        now: Long,
        price: Double?,
    ): SignalEntity {
        fun arr(xs: List<String>) = JsonArray(xs.map(::JsonPrimitive))
        val reasons =
            buildJsonObject {
                r.components.forEach { (k, c) -> put(k, arr(c.reasons)) }
                put("notes", arr(r.decision.notes))
                put("contrib", buildJsonObject { r.contributions.forEach { (k, v) -> put(k, JsonPrimitive(v)) } })
                put("evidence", buildJsonObject { r.components.forEach { (k, c) -> put(k, JsonPrimitive(c.evidence)) } })
                // The cut-offs this verdict used, so the score bar draws them, not the profile's plain lines (UI-08).
                r.decision.cutoffs?.let { c ->
                    put(
                        "cuts",
                        buildJsonObject {
                            put("buy", JsonPrimitive(c.buy))
                            put("trim", JsonPrimitive(c.trim))
                            put("sell", JsonPrimitive(c.sell))
                        },
                    )
                }
            }
        val c = r.components
        return SignalEntity(
            symbol = r.symbol,
            createdAt = now,
            action = r.decision.action.name,
            outlook = r.outlook.outlook.name,
            score = r.outlook.score,
            confidence = r.outlook.confidence,
            fundScore = c["fundamentals"]?.score ?: 0.0,
            newsScore = c["news"]?.score ?: 0.0,
            insiderScore = c["insider"]?.score ?: 0.0,
            ownershipScore = c["ownership"]?.score ?: 0.0,
            reasonsJson = reasons.toString(),
            price = price,
            macroScore = c["macro"]?.score ?: 0.0,
            regimeScore = c["regime"]?.score ?: 0.0,
            newsCoverage = r.newsCoverage,
            configVersion = r.configVersion,
        )
    }

    /**
     * Alerts for holdings: recent macro stories read in this run whose effect on the holding's sector is large,
     * and recent company stories with a strong signed impact.
     */
    suspend fun alertsFor(
        taggedIds: Collection<String>,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<Alert> {
        if (taggedIds.isEmpty()) return emptyList()
        val held =
            db
                .holdings()
                .all()
                .map { it.symbol }
                .toSet()
        if (held.isEmpty()) return emptyList()
        val stocks = db.stocks().all().filter { it.symbol in held }
        val stories =
            taggedIds
                .mapNotNull { db.stories().get(it) }
                .filter { isAlertFresh(it.firstSeen, nowMillis) }
                // Same rule as the score: a story from an unknown or low-tier outlet needs a second outlet first.
                .filter { it.countsInAnalysis() }
        if (stories.isEmpty()) return emptyList()
        val out = mutableListOf<Alert>()
        val shocks = macroShocks(stories.filter { it.symbol == MACRO_SYMBOL })
        for (st in stocks) {
            shocks.forEach { s ->
                val sens =
                    if (s.factor ==
                        MacroFactor.SECTOR_POLICY
                    ) {
                        (if (st.sector in s.sectors) 1.0 else 0.0)
                    } else {
                        config.exposure(st.sector, s.factor.wire)
                    }
                val c = sens * s.direction * s.magnitude * s.credibility * s.indiaRelevance
                if (abs(c) >=
                    0.25
                ) {
                    out +=
                        Alert(
                            st.symbol,
                            "%s %s: %s (%s · %s)".format(
                                if (c <
                                    0
                                ) {
                                    "⚠"
                                } else {
                                    "▲"
                                },
                                st.symbol,
                                s.title.take(90),
                                st.sector,
                                s.factor.label,
                            ),
                        )
                }
            }
            stories.filter { it.symbol == st.symbol }.forEach { s ->
                val c = (s.sentiment ?: 0.0) * (s.materiality ?: 0.0) * (s.credibility ?: 0.0)
                if (abs(c) >= 0.45) out += Alert(st.symbol, "%s %s: %s".format(if (c < 0) "⚠" else "▲", st.symbol, s.title.take(100)))
            }
        }
        return out.distinctBy { it.text }
    }
}
