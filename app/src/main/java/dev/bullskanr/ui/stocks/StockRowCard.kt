package dev.bullskanr.ui.stocks

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bullskanr.data.StockRow
import dev.bullskanr.data.db.UnreadCount
import dev.bullskanr.domain.Action
import dev.bullskanr.ui.components.HeroKeys
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.components.heroContainer
import dev.bullskanr.ui.components.heroText
import dev.bullskanr.ui.format.formatQty
import dev.bullskanr.ui.format.formatRupees
import dev.bullskanr.ui.theme.Motion
import dev.bullskanr.ui.theme.TabularNumbers
import dev.bullskanr.ui.theme.animationsOff
import dev.bullskanr.ui.theme.signColor
import dev.bullskanr.ui.theme.verdictColor

// ───────────────────────── stock rows ─────────────────────────

private val stockCardShape = RoundedCornerShape(16.dp)

@Composable
internal fun StockRowCard(
    r: StockRow,
    spark: List<Double>,
    previousAction: String?,
    unread: UnreadCount?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val action = r.signal?.action
    val off = animationsOff()
    val vColor = verdictColor(action)
    val barColor = if (action == null) MaterialTheme.colorScheme.outlineVariant else vColor.copy(alpha = 0.85f)
    val p = r.price
    val day = p?.prevClose?.let { (p.close - it) / it }
    Surface(
        onClick = onClick,
        shape = stockCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.heroContainer(HeroKeys.card(r.stock.symbol), stockCardShape).fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawRect(barColor, Offset.Zero, Size(5.dp.toPx(), size.height))
                }.padding(start = 19.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    r.stock.symbol,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.heroText(HeroKeys.symbol(r.stock.symbol)),
                )
                Text(
                    r.stock.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val h = r.holding
                if (h != null && p != null) {
                    val pnl = (p.close / h.avgPrice - 1)
                    Row {
                        Text("${formatQty(h.qty)} shares", style = MaterialTheme.typography.bodySmall.merge(TabularNumbers))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "%+.1f%%".format(pnl * 100),
                            style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                            color = signColor(pnl),
                        )
                    }
                } else if (unread?.notable == true) {
                    Hint(if (unread.unread == 1) "1 story not read yet" else "${unread.unread} stories not read yet")
                }
            }
            if (spark.size >= 5) {
                // Neutral line so colour on the card means only the verdict; the label says period and change.
                val monthChange = spark.last() / spark.first() - 1
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    MiniSpark(spark, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f), Modifier.width(64.dp).height(26.dp))
                    Text(
                        "1M %+.1f%%".format(monthChange * 100),
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumbers),
                        color = signColor(monthChange),
                    )
                }
                Spacer(Modifier.width(14.dp))
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // A new verdict slides up into place, so a change after a run is noticed.
                AnimatedContent(
                    targetState = action,
                    transitionSpec = { if (off) Motion.None else verdictChange() },
                    label = "verdict",
                ) { shown ->
                    Text(
                        Action.labelFor(shown) ?: "Not analysed",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (shown == null) MaterialTheme.colorScheme.onSurfaceVariant else verdictColor(shown),
                        modifier = Modifier.heroText(HeroKeys.verdict(r.stock.symbol)),
                    )
                }
                if (previousAction != null && previousAction != action) {
                    Hint("was " + (Action.labelFor(previousAction) ?: previousAction).lowercase())
                }
                if (p != null) {
                    Text(
                        formatRupees(p.close),
                        style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers),
                        modifier = Modifier.heroText(HeroKeys.price(r.stock.symbol)),
                    )
                    day?.let {
                        Text(
                            "%+.2f%%".format(it * 100),
                            style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                            color = signColor(it),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun MiniSpark(
    values: List<Double>,
    color: Color,
    modifier: Modifier = Modifier,
) = Spacer(
    modifier.drawWithCache {
        val min = values.min()
        val max = values.max()
        val span = (max - min).takeIf { it > 0 } ?: 1.0

        fun pt(i: Int) = Offset(size.width * i / (values.size - 1), (size.height * (1 - (values[i] - min) / span)).toFloat())
        val path =
            Path().apply {
                val first = pt(0)
                moveTo(first.x, first.y)
                for (i in 1 until values.size) pt(i).let { lineTo(it.x, it.y) }
            }
        val stroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
        onDrawBehind {
            drawPath(path, color, style = stroke)
        }
    },
)

/** Old verdict slides up and out, the new one slides up into place. */
private fun verdictChange(): ContentTransform =
    (slideInVertically(tween(Motion.MEDIUM, easing = Motion.EmphasizedDecelerate)) { it / 2 } + fadeIn(tween(Motion.MEDIUM))) togetherWith
        (slideOutVertically(tween(Motion.SHORT, easing = Motion.EmphasizedAccelerate)) { -it / 2 } + fadeOut(tween(Motion.SHORT)))
