package dev.bullskanr.data.db

import dev.bullskanr.domain.news.NewsTrust

/** Whether this story may influence the analysis: see [NewsTrust.counts]. */
fun StoryEntity.countsInAnalysis(): Boolean = NewsTrust.counts(kind == ItemKind.ANNOUNCEMENT, sourceTier, coverage)

/** Whether this story may influence the analysis: see [NewsTrust.counts]. */
fun StorySummary.countsInAnalysis(): Boolean = NewsTrust.counts(kind == ItemKind.ANNOUNCEMENT, sourceTier, coverage)
