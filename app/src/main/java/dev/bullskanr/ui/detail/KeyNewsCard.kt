package dev.bullskanr.ui.detail

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.bullskanr.data.db.StorySummary
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.components.SectionCard

/** The few stories worth reading first, with a way into the full news page. Keeps the stock page short. */
@Composable
internal fun KeyNewsCard(
    highlights: List<NewsRowUi>,
    total: Int,
    waiting: Int,
    onOpenStory: (StorySummary) -> Unit,
    onSeeAll: () -> Unit,
    modifier: Modifier = Modifier,
) = SectionCard(modifier, title = "Key news") {
    when {
        total == 0 -> Hint("No news yet. Stories appear after the next analysis.")
        highlights.isEmpty() -> Hint("None of the $total stories has been read by the model yet.")
        else -> highlights.forEach { item -> NewsRow(item, onClick = { onOpenStory(item.story) }) }
    }
    if (waiting > 0) Hint("$waiting ${if (waiting == 1) "story is" else "stories are"} waiting for the model.")
    if (total > 0) {
        FilledTonalButton(onClick = onSeeAll, modifier = Modifier.fillMaxWidth()) {
            Text(if (total == 1) "See the story" else "See all $total stories")
        }
    }
}
