package io.github.erikfrish.herdline.ui.components

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext

/**
 * Presses, pops and bounces: a visible overshoot, about 12.6% of the move.
 * A move much shorter than 1 needs a [visibilityThreshold] below that
 * overshoot, or the spring's default 0.01 ends it before the peak.
 */
fun <T> jelly(visibilityThreshold: T? = null): SpringSpec<T> =
    spring(dampingRatio = 0.55f, stiffness = 700f, visibilityThreshold = visibilityThreshold)

/** Movement and colour: Jelly's speed, barely any overshoot (about 1.5%). */
fun <T> glide(): SpringSpec<T> = spring(dampingRatio = 0.8f, stiffness = 700f)

/** M3's emphasized-decelerate curve: what enters, and (forward, as herdr-mobile does) what leaves. */
val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

/** How long something entering takes. */
const val ENTER_MS = 200

/** How long something leaving takes. */
const val EXIT_MS = 150

/** How long a one-shot draw-in (a check, a ring) takes. */
const val SETTLE_MS = 240

/** Something arriving: 200 ms, emphasized-decelerate. */
fun <T> enter(delayMillis: Int = 0): TweenSpec<T> = tween(ENTER_MS, delayMillis, EmphasizedDecelerate)

/** Something leaving: 150 ms on the same curve. */
fun <T> exit(): TweenSpec<T> = tween(EXIT_MS, easing = EmphasizedDecelerate)

/** A one-shot draw-in: 240 ms. */
fun <T> settle(delayMillis: Int = 0): TweenSpec<T> = tween(SETTLE_MS, delayMillis, EmphasizedDecelerate)

/** How far a floating thing (a pill, a banner) comes from. */
val Travel = 16.dp

/** How far a card comes up from the composer. */
val Rise = 24.dp

/**
 * The still switch every animated value goes through: [spec] while motion is
 * [allowed] ([motionAllowed]), else a snap to the target. Impulses (a pop, a
 * bounce) skip their call instead, since snapping to where they started is nothing.
 */
fun <T> motionSpec(allowed: Boolean, spec: AnimationSpec<T>): AnimationSpec<T> = if (allowed) spec else snap()

/**
 * Squashes what this modifier and everything after it draws to [pressed] while
 * [interaction] is pressed, and springs back with [jelly] on release or cancel.
 * The scale is a draw transform: layout, touch area and semantic bounds stay at
 * rest size (a graphicsLayer would scale the bounds of the semantics after it).
 * Share the source given to the clickable, and put this before its clip and
 * background so the ripple scales with the shape. With motion off the scale
 * stays 1 and the ripple alone answers the press. A [pressed] of 1 releases.
 */
fun Modifier.pressScale(interaction: InteractionSource, pressed: Float): Modifier = composed {
    val down by interaction.collectIsPressedAsState()
    squashed(down, pressed)
}

/** [pressScale] for a control that tracks its own touch-down ([down]) instead of an [InteractionSource]: key caps. */
fun Modifier.pressScale(down: Boolean, pressed: Float): Modifier = composed { squashed(down, pressed) }

@Composable
private fun Modifier.squashed(down: Boolean, pressed: Float): Modifier {
    val allowed = motionAllowed()
    val squash = animateFloatAsState(if (down && allowed) pressed else 1f, motionSpec(allowed, jelly(pressThreshold(pressed))), label = "pressScale")
    return drawWithContent {
        val s = squash.value
        if (s == 1f) drawContent() else scale(s) { this@drawWithContent.drawContent() }
    }
}

/**
 * The app's press depths for [pressScale], one per kind of control. Rows (drawer
 * lines, menu items, settings rows) never scale: their tint answers the press.
 */
object Press {
    /** Cards and banners. */
    const val Panel = 0.985f

    /** Buttons: ChatButton, the Send and Stop faces, pills. */
    const val Button = 0.96f

    /** Icon buttons and key caps. */
    const val Icon = 0.92f
}

/**
 * Where a press spring of depth [pressed] may stop: a thirtieth of the squash,
 * so every depth reaches its overshoot (peak at 142 ms) and settles in the
 * same 246 ms. The default 0.01 is a third of a 0.97 squash and ended that
 * release at 87 ms, short of the peak. A [pressed] of 1 (a press its menu
 * released) springs back from a row's 0.97.
 */
internal fun pressThreshold(pressed: Float): Float = (1f - pressed).coerceAtLeast(0.03f) / 30f

/**
 * Whether decorative motion may run: false while the system animator duration
 * scale is 0 ("Remove animations", or a test rig), and under a surface that is
 * composed but not on screen ([LocalShown]: the closed drawer). Asked explicitly
 * because Compose's own handling is not a contract: an infinite transition at
 * scale 0 holds its end value, which says nothing about the state it stood for.
 * Every moving signal needs a still form that says the same, so a hidden one
 * stands still and draws no frames.
 */
@Composable
fun motionAllowed(): Boolean {
    val context = LocalContext.current
    remember(Unit) { AnimatorScale.watch(context.applicationContext) }
    return AnimatorScale.allowed.value && LocalShown.current
}

/** False under content that stays composed while off screen (the closed drawer's sheet): nothing there moves. */
val LocalShown = androidx.compose.runtime.compositionLocalOf { true }

/** One observer for the whole process, however many glyphs ask; composition and its callbacks run on the main thread. */
private object AnimatorScale {
    val allowed = mutableStateOf(true)
    private var watching = false

    fun watch(context: Context) {
        if (watching) return
        watching = true
        val resolver = context.contentResolver
        fun read() = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
        allowed.value = read()
        resolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
            false,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    allowed.value = read()
                }
            },
        )
    }
}
