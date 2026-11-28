package dev.bullskanr.ui.detail

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.bullskanr.data.db.StorySummary
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.theme.Dimens

/**
 * Every story for one stock: a pinned bar with the sort, filter chips with counts, and the list under sticky
 * day headings (newest first) or as one list by impact. Opened from the stock page's "Key news" card.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun StockNewsScreen(
    symbol: String,
    page: NewsPage,
    filter: NewsFilter,
    sort: NewsSort,
    onFilter: (NewsFilter) -> Unit,
    onSort: (NewsSort) -> Unit,
    onOpenStory: (StorySummary) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Back is handled by StockDetailScreen's PredictiveBackHandler, so the gesture scrubs the slide.
    val listState = rememberLazyListState()
    val scrolled = remember(listState) { derivedStateOf { listState.canScrollBackward } }
    // A new filter or sort starts at the top instead of somewhere in the middle of the old list.
    LaunchedEffect(filter, sort) { listState.scrollToItem(0) }

    Column(modifier.fillMaxSize()) {
        StockTopBar(
            title = "$symbol news",
            subtitle = page.counts[NewsFilter.ALL]?.let { if (it == 1) "1 story" else "$it stories" },
            scrolled = { scrolled.value },
            onBack = onBack,
            actions = { SortMenu(sort, onSort) },
        )
        FilterChips(page.counts, filter, onFilter)
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Dimens.screenEdge, end = Dimens.screenEdge, bottom = Dimens.screenBottom),
        ) {
            if (page.isEmpty) {
                item(key = "empty") { Hint("No stories match this filter.", Modifier.padding(top = 24.dp)) }
            }
            page.groups.forEach { group ->
                group.title?.let { title -> stickyHeader(key = "h-$title", contentType = "header") { DayHeader(title) } }
                items(group.stories, key = { it.id }, contentType = { "story" }) { item ->
                    NewsRow(item, onClick = { onOpenStory(item.story) }, modifier = Modifier.animateItem())
                }
            }
        }
    }
}

/** Filter chips with counts; empty filters are hidden unless selected. */
@Composable
private fun FilterChips(
    counts: Map<NewsFilter, Int>,
    selected: NewsFilter,
    onFilter: (NewsFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shown = remember(counts, selected) { NewsFilter.entries.filter { it == NewsFilter.ALL || it == selected || (counts[it] ?: 0) > 0 } }
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = Dimens.screenEdge, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(shown, key = { it.name }) { f ->
            FilterChip(
                selected = f == selected,
                onClick = { onFilter(f) },
                label = { Text("${f.label} ${counts[f] ?: 0}") },
            )
        }
    }
}

/** "Latest" / "Impact" button in the top bar that opens the two sort choices. */
@Composable
private fun SortMenu(
    sort: NewsSort,
    onSort: (NewsSort) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Box(modifier) {
        TextButton(onClick = { open = true }) { Text(if (sort == NewsSort.LATEST) "Latest" else "Impact") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            NewsSort.entries.forEach { s ->
                DropdownMenuItem(
                    text = { Text(s.label) },
                    onClick = {
                        onSort(s)
                        open = false
                    },
                )
            }
        }
    }
}

/** Day heading that sticks to the top while its stories scroll under it. */
@Composable
private fun DayHeader(
    title: String,
    modifier: Modifier = Modifier,
) = Surface(color = MaterialTheme.colorScheme.surface, modifier = modifier.fillMaxWidth()) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
    )
}
