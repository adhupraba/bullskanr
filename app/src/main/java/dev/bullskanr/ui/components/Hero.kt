// The two scopes below are the documented way to reach shared-transition scopes from deep in the UI
// (passing them through every composable would be noisier); they are the only app-defined composition locals.
@file:Suppress("ktlint:compose:compositionlocal-allowlist")

package dev.bullskanr.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.SharedTransitionScope.ResizeMode
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import dev.bullskanr.ui.theme.Motion

/** The shared-transition scope around the app's screens (set by AppScaffold); null where there is none (previews). */
@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }

/** The animated scope of the screen being shown or hidden by navigation (set by AppScaffold). */
val LocalNavAnimatedScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** Keys that pair an element on the stock list with the same element on the stock's page. */
object HeroKeys {
    fun card(symbol: String) = "stock-card-$symbol"

    fun symbol(symbol: String) = "stock-symbol-$symbol"

    fun price(symbol: String) = "stock-price-$symbol"

    fun verdict(symbol: String) = "stock-verdict-$symbol"
}

@OptIn(ExperimentalSharedTransitionApi::class)
private val heroBounds = BoundsTransform { _, _ -> tween(Motion.HERO, easing = Motion.Emphasized) }

/**
 * Container transform: the element (a stock row card) grows into the screen that carries the same [key]
 * (the stock's page), and shrinks back on return. Does nothing outside a navigation transition.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.heroContainer(
    key: String,
    shape: Shape,
): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val scope = LocalNavAnimatedScope.current ?: return this
    return with(shared) {
        this@heroContainer.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = scope,
            enter = fadeIn(tween(Motion.MEDIUM)),
            exit = fadeOut(tween(Motion.SHORT)),
            boundsTransform = heroBounds,
            resizeMode = ResizeMode.RemeasureToBounds,
            clipInOverlayDuringTransition = OverlayClip(shape),
        )
    }
}

/**
 * Text that flies to its counterpart on the next screen (same [key]) and scales between the two sizes,
 * e.g. the symbol on a stock row becoming the title of the stock's page.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.heroText(key: String): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val scope = LocalNavAnimatedScope.current ?: return this
    return with(shared) {
        this@heroText.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = scope,
            boundsTransform = heroBounds,
            resizeMode = ResizeMode.scaleToBounds(ContentScale.Fit, Alignment.CenterStart),
        )
    }
}
