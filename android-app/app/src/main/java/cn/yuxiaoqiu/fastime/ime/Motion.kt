package cn.yuxiaoqiu.fastime.ime

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import cn.yuxiaoqiu.yuerchu.ui.theme.YuerchuTheme

// Keyboard motion follows Yuerchu UI (DESIGN.md §5): critically damped springs
// (bounce = 0) and restrained ease-out curves. Nothing stands between a key
// tap and its feedback — presses show immediately with crisp surface shift and
// subtle scale (`pressScale = 0.97f`), never bouncy M3E corner-morphing blobs.

@Composable
internal fun <T> fastSpatial(): FiniteAnimationSpec<T> = YuerchuTheme.motion.springSpec()

@Composable
internal fun <T> defaultSpatial(): FiniteAnimationSpec<T> = YuerchuTheme.motion.springSpec()

@Composable
internal fun <T> fastEffects(): FiniteAnimationSpec<T> = YuerchuTheme.motion.fastTween()

@Composable
internal fun <T> defaultEffects(): FiniteAnimationSpec<T> = YuerchuTheme.motion.standardTween()

@Composable
internal fun <T> exitEffects(): FiniteAnimationSpec<T> = YuerchuTheme.motion.exitTween()

/** Fixed crisp `--radius-item` keycap corner; never morphs on press. */
internal val KEY_CORNER = 10.dp

/**
 * A key's animated surface fill and restrained tactile press scale (`0.97f`).
 * Pressing snaps fill immediately for zero-latency feedback; release eases back
 * smoothly on Yuerchu's ease-standard / critically damped spring.
 */
@Composable
internal fun keyLook(pressed: Boolean, fill: Color, pressedFill: Color): Pair<Color, Float> {
  val motion = YuerchuTheme.motion
  val color by animateColorAsState(
    targetValue = if (pressed) pressedFill else fill,
    animationSpec = if (pressed) snap() else fastEffects(),
    label = "key fill",
  )
  val scale by animateFloatAsState(
    targetValue = if (pressed) motion.pressScale else 1f,
    animationSpec = if (pressed) tween(motion.durInstantMs) else motion.springSpec(),
    label = "key scale",
  )
  return color to scale
}

/** 0 -> 1 on a restrained ease-out each time `key` changes (zero overshoot). */
@Composable
internal fun rememberAppear(key: Any?): Animatable<Float, AnimationVector1D> {
  val spec = fastEffects<Float>()
  val progress = remember(key) { Animatable(0f) }
  LaunchedEffect(key) { progress.animateTo(1f, spec) }
  return progress
}

/**
 * Subtle scale + opacity entrance read in the graphics layer so frames
 * recompose nothing.
 */
internal fun Modifier.popIn(
  progress: Animatable<Float, AnimationVector1D>,
  origin: TransformOrigin,
  from: Float = 0.94f,
): Modifier = graphicsLayer {
  val p = progress.value
  val scale = from + (1f - from) * p
  scaleX = scale
  scaleY = scale
  alpha = p.coerceIn(0f, 1f)
  transformOrigin = origin
}
