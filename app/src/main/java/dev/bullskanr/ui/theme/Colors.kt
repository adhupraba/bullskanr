package dev.bullskanr.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import dev.bullskanr.domain.Action

private val GainDark = Color(0xFF7BD88F)
private val GainLight = Color(0xFF1E7A3A)
private val LossDark = Color(0xFFFF8A80)
private val LossLight = Color(0xFFB3261E)
private val TrimDark = Color(0xFFFFB74D)
private val TrimLight = Color(0xFFB45309)
private val HoldDark = Color(0xFF90CAF9)
private val HoldLight = Color(0xFF1565C0)

/** True on a dark colour scheme (cached at the theme root to avoid per-item luminance math). */
@Composable
@ReadOnlyComposable
fun isDark(): Boolean = LocalIsDark.current

/** Gains, tuned for contrast on both the dark and light dynamic schemes. */
@Composable
@ReadOnlyComposable
fun gainColor(): Color = if (isDark()) GainDark else GainLight

/** Losses, tuned for contrast on both the dark and light dynamic schemes. */
@Composable
@ReadOnlyComposable
fun lossColor(): Color = if (isDark()) LossDark else LossLight

/** Gain colour above [band], loss colour below −[band], neutral in between or when unknown. */
@Composable
@ReadOnlyComposable
fun signColor(
    x: Double?,
    band: Double = 0.0,
): Color =
    when {
        x == null -> MaterialTheme.colorScheme.onSurfaceVariant
        x > band -> gainColor()
        x < -band -> lossColor()
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

/** Colour of a verdict word (Buy, Sell, …), lighter in dark mode so it stays readable. */
@Composable
@ReadOnlyComposable
fun verdictColor(action: String?): Color =
    when (action) {
        Action.BUY.name, Action.ADD.name -> gainColor()
        Action.SELL.name, Action.AVOID.name -> lossColor()
        Action.TRIM.name -> if (isDark()) TrimDark else TrimLight
        Action.HOLD.name -> if (isDark()) HoldDark else HoldLight
        else -> MaterialTheme.colorScheme.onSurface
    }
