package dev.bullskanr.ml.tagger

import kotlinx.serialization.Serializable

/** Event taxonomy tuned for Indian equities (NSE/BSE). Keep in sync with [TagSchema]. */
enum class EventType(
    val wire: String,
) {
    RESULTS("results"),
    GUIDANCE("guidance"),
    ORDER_WIN("order_win"),
    M_AND_A("m_and_a"),
    PROMOTER_BUY("promoter_buy"),
    PROMOTER_SELL("promoter_sell"),
    PLEDGE_INCREASE("pledge_increase"),
    PLEDGE_DECREASE("pledge_decrease"),
    INSIDER_BUY("insider_buy"),
    INSIDER_SELL("insider_sell"),
    BULK_BLOCK_DEAL("bulk_block_deal"),
    RATING_UPGRADE("rating_upgrade"),
    RATING_DOWNGRADE("rating_downgrade"),
    DIVIDEND_BUYBACK("dividend_buyback"),
    FUNDRAISE_DILUTION("fundraise_dilution"),
    REGULATORY_ACTION("regulatory_action"),
    LITIGATION("litigation"),
    MANAGEMENT_CHANGE("management_change"),
    MACRO_SECTOR("macro_sector"),
    RUMOR_TIP("rumor_tip"),
    OTHER("other"),
    ;

    companion object {
        private val byWire = entries.associateBy { it.wire }

        fun fromWire(s: String): EventType? = byWire[s.trim().lowercase()]
    }
}

/** Validated, clamped tag for one news item. */
data class NewsTag(
    val sentiment: Double, // -1 (very negative) .. 1 (very positive) for the company's stock
    val materiality: Double, // 0 (noise) .. 1 (likely to move the stock significantly)
    val eventType: EventType,
    val credibility: Double, // 0 (anonymous tip/rumor) .. 1 (exchange filing / company disclosure)
    val summary: String,
)

/** Raw wire shape the model emits. */
@Serializable
internal data class NewsTagWire(
    val sentiment: Double? = null,
    val materiality: Double? = null,
    val event_type: String? = null,
    val credibility: Double? = null,
    val summary: String? = null,
)
