package dev.bullskanr.domain

/**
 * NSE announcements that are routine compliance paperwork. These get a neutral, near-zero-materiality
 * tag by rule so the on-device LLM spends its time on items that matter.
 */
object AnnouncementRules {
    private val routine =
        listOf(
            "trading window",
            "certificate under sebi",
            "regulation 74(5)",
            "74(5)",
            "newspaper publication",
            "copy of newspaper",
            "loss of share certificate",
            "duplicate share certificate",
            "issue of duplicate",
            "compliance certificate",
            "statement of investor complaints",
            "investor complaints",
            "esop",
            "esos",
            "allotment of equity shares under",
            "employee stock option",
            "change in rta",
            "registrar and share transfer",
            "closure of trading window",
            "secretarial compliance",
            "reg. 24a",
            "regulation 24a",
            "record date",
            "book closure",
            "intimation of analyst",
            "analysts/institutional investor meet",
            "analyst / investor meet",
            "schedule of analyst",
            "audio recording",
            "transcript",
            "video recording",
            "web-link",
            "weblink",
        )

    fun isRoutine(
        desc: String,
        text: String,
    ): Boolean {
        val t = (desc + " " + text).lowercase()
        // Never treat results / outcomes / orders / acquisitions as routine even if they mention a keyword.
        val important =
            listOf(
                "financial result",
                "outcome of board",
                "acquisition",
                "order",
                "fraud",
                "resignation",
                "default",
                "penalty",
                "sebi order",
            )
        if (important.any { it in t }) return false
        return routine.any { it in t }
    }
}
