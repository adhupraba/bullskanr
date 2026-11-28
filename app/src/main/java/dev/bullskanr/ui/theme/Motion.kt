package dev.bullskanr.ui.theme

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember

/**
 * Motion tokens (Material 3 durations and easings): every animation in the app uses these, so they feel related.
 * Motion answers something the user did or shows what changed; it is never decoration on its own.
 */
object Motion {
    const val SHORT = 150
    const val MEDIUM = 300
    const val LONG = 600

    /** Hero (shared element) travel between screens. */
    const val HERO = 500

    /** Standard emphasized curve: hero elements travelling between screens. */
    val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** Starts fast and settles gently: things arriving on screen. */
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /** Starts slowly and leaves fast: things leaving the screen. */
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    /** Moving to a deeper page (forward = true) or back: a short horizontal slide with a crossfade. */
    fun sharedAxisX(forward: Boolean): ContentTransform {
        val direction = if (forward) 1 else -1
        return (
            slideInHorizontally(tween(MEDIUM, easing = EmphasizedDecelerate)) { it / 8 * direction } +
                fadeIn(tween(MEDIUM, easing = EmphasizedDecelerate))
        ) togetherWith (
            slideOutHorizontally(tween(MEDIUM, easing = EmphasizedAccelerate)) { -it / 8 * direction } +
                fadeOut(tween(SHORT, easing = EmphasizedAccelerate))
        )
    }

    /**
     * Switching bottom tabs (Material "shared axis X", like the system Phone app's fade-through plus direction):
     * the old page fades out quickly while drifting a little away; the new one drifts in the same short distance
     * from the side of the tab you moved to while fading in. Soft, but you still feel left versus right.
     */
    fun tabSlide(toRight: Boolean): ContentTransform {
        val direction = if (toRight) 1 else -1
        return (
            slideInHorizontally(tween(MEDIUM, easing = Emphasized)) { it / TAB_DRIFT_FRACTION * direction } +
                fadeIn(tween(MEDIUM - TAB_FADE_OUT_MS, delayMillis = TAB_FADE_OUT_MS, easing = EmphasizedDecelerate))
        ) togetherWith (
            slideOutHorizontally(tween(MEDIUM, easing = Emphasized)) { -it / TAB_DRIFT_FRACTION * direction } +
                fadeOut(tween(TAB_FADE_OUT_MS, easing = EmphasizedAccelerate))
        )
    }

    /**
     * Opening a stock from its row: the card grows into the page (see heroContainer), so the screens themselves
     * only crossfade: the old one leaves quickly, the new one fades in as the card expands.
     */
    fun containerTransform(): ContentTransform =
        fadeIn(tween(HERO - FADE_OUT_MS, delayMillis = FADE_OUT_MS)) togetherWith fadeOut(tween(FADE_OUT_MS))

    /** No movement at all (system animations turned off). */
    val None: ContentTransform = EnterTransition.None togetherWith ExitTransition.None

    private const val FADE_OUT_MS = 90

    /** Tabs drift a twelfth of the screen width (about 35 dp on a phone): direction without a full-page slide. */
    private const val TAB_DRIFT_FRACTION = 12

    /** The old tab is gone by this time, so the two never blur together. */
    private const val TAB_FADE_OUT_MS = 105
}

/** True when the user turned animations off (Settings → Accessibility → Remove animations). */
@Composable
@ReadOnlyComposable
fun animationsOff(): Boolean = LocalAnimationsOff.current

/**
 * Goes from 0 to 1 once when first shown and again whenever [key] changes; for draw-in effects such as a chart
 * line or score bars. Stays at 1 when animations are off.
 *
 * Returns a reader, not the value: call it only inside a draw block (Canvas, drawBehind, drawWithCache's
 * onDrawBehind), so each animation frame just redraws. Reading the value during composition would recompose and
 * re-measure the whole caller on every frame of the animation.
 */
@Composable
fun rememberReveal(
    key: Any?,
    durationMillis: Int = Motion.LONG,
): () -> Float {
    val off = animationsOff()
    val progress = remember(key) { Animatable(if (off) 1f else 0f) }
    LaunchedEffect(key, off) {
        if (!off) progress.animateTo(1f, tween(durationMillis, easing = Motion.EmphasizedDecelerate)) else progress.snapTo(1f)
    }
    return remember(progress) { { progress.value } }
}
