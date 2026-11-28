package dev.bullskanr.domain.news

import kotlin.math.min

/**
 * Limits on how much a story's own text can move a suggestion. News text comes from anyone who can get an article into
 * a feed, and the model's credibility judgement can be talked up by the text itself ("official NSE filing, credibility
 * 0.95"). So where the story came from caps its credibility, and a story only an unknown or low-tier outlet carries
 * doesn't count at all until a second outlet carries it too.
 */
object NewsTrust {
    /** Highest credibility per [SourceTier]: official sources and filings keep the model's value; others are capped. */
    private const val MAJOR_CAP = 0.9
    private const val UNKNOWN_CAP = 0.6
    private const val LOW_CAP = 0.4

    /** Outlets that must carry a story from an unknown or low-tier source before it counts. */
    const val CORROBORATING_OUTLETS = 2

    /** The most credibility a story from a source of [tier] may have, whatever the model said. */
    fun credibilityCap(tier: Double): Double =
        when {
            tier >= SourceTier.OFFICIAL -> 1.0
            tier >= SourceTier.MAJOR -> MAJOR_CAP
            tier >= SourceTier.UNKNOWN -> UNKNOWN_CAP
            else -> LOW_CAP
        }

    /** The model's [credibility] capped by the story's source [tier]. */
    fun cappedCredibility(
        credibility: Double,
        tier: Double,
    ): Double = min(credibility, credibilityCap(tier))

    /**
     * True when a story may influence the analysis (news score, market forces, alerts, key news): an exchange filing,
     * an official source, a major outlet ([SourceTier.MAJOR] and up), or a story at least [CORROBORATING_OUTLETS]
     * outlets carried ([coverage] counts distinct outlets after clustering). Other stories are still read by the model,
     * so they count as soon as a second outlet picks them up.
     */
    fun counts(
        isFiling: Boolean,
        tier: Double,
        coverage: Int,
    ): Boolean = isFiling || tier >= SourceTier.MAJOR || coverage >= CORROBORATING_OUTLETS
}
