package dev.bullskanr.ui.format

import dev.bullskanr.domain.Action

// Plain-language labels for codes stored in the database and produced by the scoring engine.

/** Plain-language verdict: "Worth buying", "Keep holding", … */
fun actionSentence(action: String?): String =
    when (action) {
        Action.BUY.name -> "Worth buying"
        Action.ADD.name -> "Worth adding to"
        Action.HOLD.name -> "Keep holding"
        Action.TRIM.name -> "Consider selling part"
        Action.SELL.name -> "Consider selling"
        Action.WATCH.name -> "Keep watching"
        Action.AVOID.name -> "Avoid for now"
        else -> "Not analysed yet"
    }

/** Name of a score component ("fundamentals" → "Results"). */
fun componentLabel(key: String) =
    when (key) {
        "fundamentals" -> "Results"
        "news" -> "News"
        "insider" -> "Insider trades"
        "ownership" -> "Ownership"
        "macro" -> "World events"
        "regime" -> "Market mood"
        else -> key.replaceFirstChar { it.uppercase() }
    }

/** Name of a news event type ("order_win" → "Order win"). */
fun eventLabel(wire: String?): String =
    when (wire) {
        null, "", "other" -> "General"
        "results" -> "Results"
        "guidance" -> "Guidance"
        "order_win" -> "Order win"
        "m_and_a" -> "Deal / M&A"
        "promoter_buy" -> "Promoter buying"
        "promoter_sell" -> "Promoter selling"
        "pledge_increase" -> "Pledge up"
        "pledge_decrease" -> "Pledge released"
        "insider_buy" -> "Insider buying"
        "insider_sell" -> "Insider selling"
        "bulk_block_deal" -> "Block deal"
        "rating_upgrade" -> "Upgrade"
        "rating_downgrade" -> "Downgrade"
        "dividend_buyback" -> "Dividend / buyback"
        "fundraise_dilution" -> "Fund-raise"
        "regulatory_action" -> "Regulatory"
        "litigation" -> "Legal"
        "management_change" -> "Management"
        "macro_sector" -> "Sector trend"
        "rumor_tip" -> "Rumour / tip"
        else -> wire.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

/** How much a story matters, from its materiality (0–1). */
fun impactLabel(materiality: Double?): String =
    when {
        materiality == null -> ""
        materiality >= 0.8 -> "Very high impact"
        materiality >= 0.5 -> "High impact"
        materiality >= 0.2 -> "Some impact"
        else -> "Low impact"
    }

/** Readable sector name for a sector bucket ("POWER_UTIL" → "Power & utilities"). */
fun sectorLabel(bucket: String) =
    when (bucket) {
        "IT" -> "IT services"
        "BANK" -> "Banks"
        "NBFC" -> "Finance (NBFC)"
        "INSURANCE" -> "Insurance"
        "REFINING_OMC" -> "Refining & fuel retail"
        "OIL_GAS_UPSTREAM" -> "Oil & gas production"
        "PAINTS_CHEM" -> "Paints & chemicals"
        "AUTO" -> "Autos"
        "METALS" -> "Metals & mining"
        "PHARMA" -> "Pharma & healthcare"
        "FMCG" -> "Consumer staples"
        "CEMENT_INFRA" -> "Cement & infrastructure"
        "POWER_UTIL" -> "Power & utilities"
        "REALTY" -> "Real estate"
        "AIRLINES_TRAVEL" -> "Travel & airlines"
        "DEFENCE" -> "Defence"
        "TELECOM" -> "Telecom"
        "CAPITAL_GOODS" -> "Capital goods"
        else -> "Other"
    }
