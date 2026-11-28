package dev.bullskanr.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

object ItemKind {
    const val NEWS = "NEWS"
    const val ANNOUNCEMENT = "ANNOUNCEMENT"
    const val MACRO = "MACRO"
}

const val MACRO_SYMBOL = "MACRO"

/** Raw headline/filing as fetched from one source. Tagging and scoring happen on its [StoryEntity]. */
@Entity(tableName = "items", indices = [Index("symbol"), Index("storyId"), Index("publishedAt")])
data class ItemEntity(
    /** sha1(symbol + normalized title). */
    @PrimaryKey val id: String,
    val symbol: String,
    val kind: String,
    val source: String,
    val title: String,
    val body: String,
    val url: String,
    val publishedAt: Long,
    val fetchedAt: Long,
    val storyId: String? = null,
)

/** Shared fields needed to parse macro shocks from either a full [StoryEntity] or a [StorySummary] projection. */
interface MacroStoryFields {
    val factorsJson: String?

    /** When the story first appeared: its news decays from here, not from the latest article about it (SCORE-04). */
    val firstSeen: Long
    val lastSeen: Long
    val credibility: Double?
    val indiaRelevance: Double?
    val persistence: String?
    val title: String
    val source: String
}

/**
 * One real-world story, possibly reported by several outlets (clustered items).
 * The model reads the representative once; the scorer counts the story once, weighted by coverage.
 * symbol = "MACRO" for market-wide / geopolitical stories.
 * Index (symbol, lastSeen) serves "this stock's stories, newest first"; lastSeen alone serves cleanup and macro windows.
 */
@Entity(tableName = "stories", indices = [Index("symbol", "lastSeen"), Index("taggedAt"), Index("lastSeen")])
data class StoryEntity(
    @PrimaryKey val id: String,
    val symbol: String,
    val kind: String,
    override val title: String,
    val body: String,
    val url: String,
    override val source: String,
    val sourceTier: Double,
    override val firstSeen: Long,
    override val lastSeen: Long,
    val coverage: Int = 1,
    /** Distinct source names, " · " separated. */
    val sources: String,
    /** Normalised content tokens (space separated) used for clustering. */
    val tokens: String,
    val namesCompany: Boolean = true,
    val sentiment: Double? = null,
    val materiality: Double? = null,
    val eventType: String? = null,
    override val credibility: Double? = null,
    /** MACRO only: JSON array of {factor, direction, magnitude, sectors}. */
    override val factorsJson: String? = null,
    override val persistence: String? = null,
    override val indiaRelevance: Double? = null,
    val taggedAt: Long? = null,
    /** "llm", "rule" or "fallback". */
    val taggedBy: String? = null,
    val tagError: String? = null,
    val tagAttempts: Int = 0,
    /** Which model read it, e.g. "Cloudflare Workers AI · @cf/openai/gpt-oss-120b" or "gemma-4-E4B-it-gpu · GPU". */
    val taggedModel: String? = null,
) : MacroStoryFields
