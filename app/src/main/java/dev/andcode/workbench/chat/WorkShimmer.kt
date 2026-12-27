package dev.andcode.workbench

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.delay

internal const val WORK_SHIMMER_CYCLE_MS = 1_600
internal const val ACTIVITY_SUMMARY_DEBOUNCE_MS = 480L

/**
 * Stabilizes live tool-summary text during parallel tool bursts so the collapsed work bar
 * does not flicker on rapid completions. Final completed summaries appear immediately.
 */
@Composable
internal fun rememberStableActivitySummary(
  summary: String,
  live: Boolean,
  key: String,
  debounceMs: Long = ACTIVITY_SUMMARY_DEBOUNCE_MS,
): String {
  var displayed by remember(key) { mutableStateOf(summary) }
  var wasLive by remember(key) { mutableStateOf(live) }
  LaunchedEffect(key, summary, live) {
    if (!live || !wasLive) {
      displayed = summary
      wasLive = live
    } else if (summary != displayed) {
      delay(debounceMs)
      displayed = summary
      wasLive = true
    }
  }
  return if (!live) summary else displayed
}

internal const val LIVE_PHASE_DEBOUNCE_MS = 700L
private val STABLE_LIVE_PHASE_LABELS = setOf("工作中", "思考中", "回复中", "准备工具", "子组运行中")

/** Keep short work/think phase fluctuations from making the live status pill flicker. */
@Composable
internal fun rememberStableLivePhaseLabel(
  label: String,
  active: Boolean,
  key: String,
  debounceMs: Long = LIVE_PHASE_DEBOUNCE_MS,
): String {
  if (!active || label !in STABLE_LIVE_PHASE_LABELS) return label
  var displayed by remember(key) { mutableStateOf(label) }
  LaunchedEffect(key, label, debounceMs) {
    if (label != displayed) {
      delay(debounceMs)
      displayed = label
    }
  }
  return displayed
}

/**
 * Subtle, restrained diagonal light sweep inspired by desktop coding workbenches.
 * Only animates while [active] is true so idle rows consume zero animation frames.
 */
internal fun Modifier.diagonalWorkShimmer(
  active: Boolean,
  highlightColor: Color,
  cycleMs: Int = WORK_SHIMMER_CYCLE_MS,
): Modifier =
  if (!active) this
  else composed {
    val state by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    if (!state.isAtLeast(Lifecycle.State.STARTED)) Modifier
    else {
      val transition = rememberInfiniteTransition(label = "work-shimmer")
      val progress = transition.animateFloat(
        initialValue = -0.45f,
        targetValue = 1.45f,
        animationSpec = infiniteRepeatable(
          animation = tween(durationMillis = cycleMs, easing = LinearEasing),
          repeatMode = RepeatMode.Restart,
        ),
        label = "work-shimmer-sweep",
      )
      Modifier.drawWithCache {
        val w = size.width
        val h = size.height
        val band = (w * 0.28f).coerceIn(36f, 120f)
        val span = band * 2f + h * 0.65f
        val brush = Brush.linearGradient(
          0f to Color.Transparent,
          0.35f to highlightColor.copy(alpha = 0.08f),
          0.5f to highlightColor.copy(alpha = 0.20f),
          0.65f to highlightColor.copy(alpha = 0.08f),
          1f to Color.Transparent,
          start = Offset.Zero,
          end = Offset(span, h),
        )
        val bandSize = Size(span, h)
        onDrawWithContent {
          drawContent()
          if (w > 0f && h > 0f) clipRect {
            translate(left = w * progress.value - band) {
              drawRect(brush = brush, size = bandSize)
            }
          }
        }
      }
    }
  }

internal fun formatProbeMillis(millis: Long): String {
  val clamped = millis.coerceAtLeast(1L)
  return if (clamped < 1_000L) "${clamped}ms" else String.format(java.util.Locale.US, "%.1fs", clamped / 1000.0)
}
