package dev.bullskanr.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

/** One spacing system for every screen. */
object Dimens {
    val screenEdge = 16.dp
    val screenTop = 8.dp
    val screenBottom = 32.dp
    val sectionGap = 12.dp
    val cardPadding = 16.dp
    val cardGap = 8.dp
}

/** Tabular figures so numbers line up in columns: `style.merge(TabularNumbers)`. */
val TabularNumbers = TextStyle(fontFeatureSettings = "tnum")
