package dev.bullskanr.domain

/** Maps NSE industry strings (e.g. "Computers - Software", "Refineries", "Banks") to macro-exposure buckets. */
object Sectors {
    val buckets =
        listOf(
            "IT",
            "BANK",
            "NBFC",
            "INSURANCE",
            "REFINING_OMC",
            "OIL_GAS_UPSTREAM",
            "PAINTS_CHEM",
            "AUTO",
            "METALS",
            "PHARMA",
            "FMCG",
            "CEMENT_INFRA",
            "POWER_UTIL",
            "REALTY",
            "AIRLINES_TRAVEL",
            "DEFENCE",
            "TELECOM",
            "CAPITAL_GOODS",
            "OTHER",
        )

    // Order matters: first match wins.
    private val rules: List<Pair<Regex, String>> =
        listOf(
            "defen[cs]e|aerospace|shipbuild" to "DEFENCE",
            "software|computers|it services|it enabled|information technology" to "IT",
            "insurance" to "INSURANCE",
            // Before "bank": "Non Banking Financial Company" contains "bank" but is an NBFC.
            "non[- ]?banking|nbfc" to "NBFC",
            "bank" to "BANK",
            // "financ" covers Finance, Financial Services and Financial Institution (e.g. REC, PFC, IRFC).
            "financ|nbfc|asset management|broking|lending" to "NBFC",
            "refiner|oil marketing|petroleum products|lubricant" to "REFINING_OMC",
            "oil explor|exploration|crude oil|natural gas|gas distribution|oil & gas|oil and gas" to "OIL_GAS_UPSTREAM",
            "paint|varnish|chemical|petrochem|fertili|pesticide|agro chem|dyes|pigment" to "PAINTS_CHEM",
            "auto|tyre|tractor|two wheeler|2/3 wheeler|commercial vehicle|passenger car" to "AUTO",
            "steel|iron|metal|alumin|copper|zinc|mining|minerals" to "METALS",
            "pharma|drug|healthcare|hospital|diagnostic|biotech|medical" to "PHARMA",
            "fmcg|consumer food|food|beverage|personal care|tobacco|household|dairy|sugar|tea|edible oil" to "FMCG",
            "cement|construction|infrastructure|engineering & construction|roads" to "CEMENT_INFRA",
            "power|electric utilit|utilities|renewable|solar|wind energy" to "POWER_UTIL",
            "realty|real estate|residential|commercial projects" to "REALTY",
            "airline|aviation|travel|hotel|tourism|hospitality" to "AIRLINES_TRAVEL",
            "telecom" to "TELECOM",
            "capital goods|industrial machinery|electrical equipment|engineering|cables|heavy electrical" to "CAPITAL_GOODS",
        ).map { (p, b) -> Regex(p, RegexOption.IGNORE_CASE) to b }

    fun bucket(industry: String?): String {
        val s = industry?.trim().orEmpty()
        if (s.isEmpty()) return "OTHER"
        return rules.firstOrNull { it.first.containsMatchIn(s) }?.second ?: "OTHER"
    }
}
