package dev.andcode.workbench

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.*
import android.view.WindowManager.LayoutParams as WindowParams
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class OverlayMode { RUNNING, RETRY, REVIEW, NETWORK, TERMINAL }

internal data class OverlayStatus(
  val mode: OverlayMode,
  val title: String,
  val detail: String,
  val elapsed: String = "",
  val stopLabel: String = "停止",
)

/** Never display a command, its directory, or approval credentials over another app. */
internal fun overlayStatus(state: RuntimeStatus, now: Long, elapsedNow: Long): OverlayStatus {
  val elapsed = if (state.active && state.startedElapsedMs != null) {
    formatClockDuration(state.workMillis(elapsedNow))
  } else ""
  val multi = state.activeRunCount > 1
  val stopLabel = "全部停止"
  // Use a small allowlist: phase may include the host of a private request.
  return when {
    state.approval != null -> {
      val detail =
        if (state.pendingApprovals > 1) "回到会话确认 ${state.pendingApprovals} 项命令"
        else "回到会话确认命令"
      OverlayStatus(OverlayMode.REVIEW, "等待审批", detail, elapsed, stopLabel)
    }
    state.retryAt > now -> {
      val seconds = (state.retryAt - now - 1) / 1000 + 1
      OverlayStatus(OverlayMode.RETRY, "待重试", "${seconds} 秒后自动重试", elapsed, stopLabel)
    }
    state.networkWarning.isNotBlank() -> {
      val hint = when {
        "数据" in state.networkWarning -> "请检查后台数据权限"
        "Doze" in state.networkWarning -> "请检查省电设置"
        else -> "请检查网络连接"
      }
      OverlayStatus(OverlayMode.NETWORK, "网络波动", hint, elapsed, stopLabel)
    }
    multi -> {
      val detail = if (state.retryingCount > 0) "其中 ${state.retryingCount} 个待重试" else ""
      OverlayStatus(OverlayMode.RUNNING, "${state.activeRunCount} 个任务", detail, elapsed, stopLabel)
    }
    else -> {
      val title = when (state.phase) {
        "正在手机上执行命令", "正在执行命令" -> "执行命令"
        "正在启动任务服务" -> "启动中"
        "正在操作手机" -> "操作手机"
        "正在压缩上下文" -> "压缩中"
        else -> "工作中"
      }
      OverlayStatus(OverlayMode.RUNNING, title, "", elapsed, stopLabel)
    }
  }
}

internal fun dockRight(center: Float, velocity: Float, midpoint: Float) =
  center + velocity * .12f >= midpoint

/**
 * Restrained, single-surface floating pill aligned with AndCode's warm paper & ink palette.
 * Collapsed: status dot + concise phase + tabular elapsed timer.
 * Expanded: reveals a quiet hairline separator and compact text actions.
 */
internal class TaskOverlayController(
  private val context: Context,
  val owner: String,
  open: () -> Unit,
  stop: () -> Unit,
  hide: () -> Unit,
  private val failure: (Exception) -> Unit,
  savedPosition: OverlayPosition? = null,
) {
  private val windows = context.getSystemService(WindowManager::class.java)
  private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
  private val density = context.resources.displayMetrics.density
  private fun dp(value: Int) = (density * value).roundToInt()
  private fun dpF(value: Float) = density * value

  private val regularFont: Typeface =
    prefs.getString("font.path", "").orEmpty().takeIf { it.isNotBlank() }
      ?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() }
      ?: runCatching { ResourcesCompat.getFont(context, R.font.anthropic_serif_sc_regular) }.getOrNull()
      ?: Typeface.create("sans-serif", Typeface.NORMAL)

  private val dark = when (prefs.getInt("theme", 0)) {
    1 -> false
    2 -> true
    else ->
      (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES
  }

  private val colors = MacaronPalette.scheme(prefs.getInt("palette", 0), dark)
  private val paper = (if (dark) colors.surface else colors.background).toArgb()
  private val ink = colors.onSurface.toArgb()
  private val muted = colors.onSurfaceVariant.toArgb()
  private val hairlineColor = colors.outlineVariant.toArgb()
  private val danger = colors.error.toArgb()
  private val warmAmber = if (dark) 0xFFD99A52.toInt() else 0xFFC4843E.toInt()
  private val reviewTint = if (dark) 0xFFF0B693.toInt() else 0xFF9D482C.toInt()
  private val scale = context.resources.configuration.fontScale.coerceAtLeast(1f)
  private val collapsedWidth = dp(52) + dpF(94f * scale).roundToInt()
  private val expandedWidth = maxOf(dp(220), dp(52) + dpF(112f * scale).roundToInt())
  private val collapsedHeight = maxOf(dp(40), dpF(24f * scale).roundToInt())
  private val hintHeight = dpF(18f * scale).roundToInt() + dp(6)
  private val ruleHeight = maxOf(1, dpF(.6f).roundToInt())
  private val actionsHeight = maxOf(dp(48), dpF(24f * scale).roundToInt())
  private val expandedHeight: Int get() = collapsedHeight + ruleHeight + actionsHeight +
    if (presentation?.detail.isNullOrEmpty()) 0 else hintHeight

  private val surface = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    cornerRadius = dpF(19f)
  }

  private val card = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    background = surface
    clipToOutline = true
    elevation = dpF(4f)
    layoutDirection = View.LAYOUT_DIRECTION_LTR
  }

  private val header = LinearLayout(context).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
  }

  private val indicator = View(context).apply {
    background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
  }

  private fun textLabel(sizeSp: Float, tint: Int, tabular: Boolean = false) =
    TextView(context).apply {
      typeface = regularFont
      setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
      setTextColor(tint)
      isSingleLine = true
      ellipsize = TextUtils.TruncateAt.END
      gravity = Gravity.CENTER_VERTICAL
      includeFontPadding = false
      if (tabular) fontFeatureSettings = "tnum"
    }

  private val titleView = textLabel(13f, ink)
  private val timerView = textLabel(12.5f, muted, tabular = true).apply {
    gravity = Gravity.CENTER_VERTICAL or Gravity.END
  }
  private val detailView = textLabel(11.5f, muted)
  private val divider = View(context).apply {
    setBackgroundColor(ColorUtils.setAlphaComponent(hairlineColor, if (dark) 95 else 115))
  }
  private val actions = LinearLayout(context).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
  }

  private val safe = Rect()
  private val params = WindowParams(
    collapsedWidth,
    collapsedHeight,
    WindowParams.TYPE_APPLICATION_OVERLAY,
    WindowParams.FLAG_NOT_FOCUSABLE or
      WindowParams.FLAG_NOT_TOUCH_MODAL or
      WindowParams.FLAG_WATCH_OUTSIDE_TOUCH,
    PixelFormat.TRANSLUCENT,
  ).apply {
    gravity = Gravity.TOP or Gravity.LEFT
    if (Build.VERSION.SDK_INT >= 30) {
      // Let WindowManager choose the origin, including any cutout constraint.
      setFitInsetsTypes(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
      setFitInsetsIgnoringVisibility(true)
    }
  }

  private val slop = ViewConfiguration.get(context).scaledTouchSlop
  private var attached = false
  private var exiting = false
  private var expanded = false
  private var fraction = 0f
  var position = OverlayPosition.forRun(owner, savedPosition)
    private set
  private val right get() = position.right
  private var presentation: OverlayStatus? = null
  private var morph: ValueAnimator? = null
  private var snap: ValueAnimator? = null
  private var tracker: VelocityTracker? = null
  private var startX = 0
  private var startY = 0
  private var downX = 0f
  private var downY = 0f
  private var dragged = false

  private val openButton = actionButton("回到会话", ink, open, 1.35f)
  private val hideButton = actionButton("隐藏", muted, hide, 0.85f)
  private val stopButton = actionButton("停止", muted, stop, 1.2f)
  private var stopIdleLabel = "停止"
  private var confirmingStop = false
  private val disarm = Runnable { setConfirming(false) }

  init {
    header.setPadding(dp(14), 0, dp(14), 0)
    header.addView(indicator, LinearLayout.LayoutParams(dp(6), dp(6)).apply {
      marginEnd = dp(8)
    })
    header.addView(titleView, LinearLayout.LayoutParams(0, -1, 1f).apply {
      marginEnd = dp(6)
    })
    header.addView(timerView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, -1))
    header.setOnClickListener { expand(!expanded) }
    header.setOnTouchListener { view, event -> gesture(view, event) }

    card.addView(header, -1, collapsedHeight)

    detailView.setPadding(dp(28), 0, dp(12), dp(6))
    card.addView(detailView, -1, hintHeight)

    card.addView(divider, LinearLayout.LayoutParams(-1, ruleHeight).apply {
      marginStart = dp(10)
      marginEnd = dp(10)
    })

    actions.setPadding(dp(6), 0, dp(6), 0)
    card.addView(actions, -1, actionsHeight)
    hideButton.contentDescription = "本次任务隐藏悬浮窗"
    stopButton.contentDescription = "全部停止（包括子组）"
    stopButton.setOnClickListener {
      if (attached && !exiting && expanded && fraction == 1f) {
        if (confirmingStop) {
          setConfirming(false)
          stop()
        } else setConfirming(true)
      }
    }

    card.setOnTouchListener { _, event ->
      if (event.actionMasked == MotionEvent.ACTION_OUTSIDE && expanded) expand(false)
      false
    }
  }

  private fun setConfirming(value: Boolean) {
    card.removeCallbacks(disarm)
    confirmingStop = value
    stopButton.text = if (value) "确认" else stopIdleLabel
    stopButton.contentDescription = if (value) "确认${stopIdleLabel}任务" else "${stopIdleLabel}任务"
    stopButton.setTextColor(if (value) danger else muted)
    if (value) card.postDelayed(disarm, 3500L)
  }

  private fun actionButton(name: String, tint: Int, invoke: () -> Unit, weight: Float = 1f): TextView {
    val button = textLabel(12.5f, tint).apply {
      text = name
      gravity = Gravity.CENTER
      contentDescription = name
      background = RippleDrawable(
        ColorStateList.valueOf(ColorUtils.setAlphaComponent(tint, 30)), null,
        GradientDrawable().apply { cornerRadius = dpF(10f); setColor(Color.WHITE) },
      )
      isFocusable = true
      setOnClickListener {
        if (attached && !exiting && expanded && fraction == 1f) {
          setConfirming(false)
          invoke()
        }
      }
    }
    actions.addView(button, LinearLayout.LayoutParams(0, -1, weight))
    return button
  }

  fun show(state: RuntimeStatus) = show(overlayStatus(state, System.currentTimeMillis(), SystemClock.elapsedRealtime()))

  fun show(next: OverlayStatus) {
    val previous = presentation
    if (next != previous) {
      presentation = next
      if (next.title != previous?.title) titleView.text = next.title
      if (next.stopLabel != previous?.stopLabel) {
        stopIdleLabel = next.stopLabel
        if (!confirmingStop) {
          stopButton.text = stopIdleLabel
          stopButton.contentDescription = "${stopIdleLabel}任务"
        }
      }
      if (next.elapsed != previous?.elapsed) {
        timerView.text = next.elapsed
        timerView.visibility = if (next.elapsed.isNotEmpty()) View.VISIBLE else View.GONE
      }
      if (next.detail != previous?.detail) {
        detailView.text = next.detail
        if (attached && expanded && !exiting && next.detail.isEmpty() != previous?.detail.isNullOrEmpty()) {
          layout(fraction)
        }
      }
      header.contentDescription = description(next)
      if (next.mode != previous?.mode) {
        setConfirming(false)
        val review = next.mode == OverlayMode.REVIEW
        val terminal = next.mode == OverlayMode.TERMINAL
        val dotTint = when {
          terminal && next.title == "任务失败" -> danger
          terminal -> colors.primary.toArgb()
          review -> reviewTint
          else -> warmAmber
        }
        stopButton.visibility = if (terminal) View.GONE else View.VISIBLE
        hideButton.text = if (terminal) "关闭" else "隐藏"
        hideButton.contentDescription = if (terminal) "关闭任务结果悬浮窗" else "本次任务隐藏悬浮窗"
        titleView.setTextColor(if (review) reviewTint else ink)
        openButton.text = if (review) "去审批" else "回到会话"
        openButton.contentDescription = if (review) "打开 AndCode 审批" else "回到 AndCode 会话"
        (indicator.background as GradientDrawable).setColor(dotTint)
        surface.setColor(paper)
        surface.setStroke(ruleHeight, ColorUtils.setAlphaComponent(hairlineColor, 195))
        if (attached && expanded && !exiting) layout(fraction)
      }
    }
    if (attached && !exiting) return
    exiting = false
    card.animate().cancel()
    measureSafeArea()
    if (!attached) {
      params.x = if (right) safe.right - collapsedWidth else safe.left
      layout(0f)
      windows.addView(card, params)
      attached = true
      card.alpha = 0f
      card.scaleX = .95f
      card.scaleY = .95f
    } else {
      layout(if (expanded) 1f else 0f)
    }
    card.animate()
      .alpha(1f)
      .scaleX(1f)
      .scaleY(1f)
      .setDuration(180L)
      .setInterpolator(DecelerateInterpolator(1.6f))
      .start()
  }

  private fun description(status: OverlayStatus): String {
    val time = if (status.elapsed.isEmpty()) "" else if (status.mode == OverlayMode.TERMINAL)
      "，用时 ${status.elapsed}" else "，已运行 ${status.elapsed}"
    return "AndCode，" + status.title + time + if (expanded) "，点按收起" else "，点按展开，拖动贴边"
  }

  private fun measureSafeArea() {
    if (Build.VERSION.SDK_INT >= 30) {
      val metrics = windows.currentWindowMetrics
      val bars = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
      val fitted = metrics.windowInsets.getInsetsIgnoringVisibility(bars)
      val guard = metrics.windowInsets.getInsetsIgnoringVisibility(
        bars or WindowInsets.Type.mandatorySystemGestures()
      )
      // x/y are offsets in the fitted frame, not absolute display coordinates.
      safe.set(
        guard.left - fitted.left, 0,
        metrics.bounds.width() - fitted.left - guard.right,
        metrics.bounds.height() - fitted.top - guard.bottom,
      )
    } else {
      val metrics = context.resources.displayMetrics
      safe.set(0, 0, metrics.widthPixels, metrics.heightPixels)
    }
    // y=0 is the usable top on both legacy and explicitly fitted windows.
    val margin = dp(8)
    safe.left += margin
    safe.right -= margin
    safe.bottom -= margin
  }

  private fun layout(progress: Float) {
    fraction = progress
    val previous = params.width
    val targetWidth = collapsedWidth + ((expandedWidth - collapsedWidth) * progress).roundToInt()
    val targetHeight = collapsedHeight + ((expandedHeight - collapsedHeight) * progress).roundToInt()
    params.width = minOf(targetWidth, safe.width()).coerceAtLeast(1)
    params.height = minOf(targetHeight, safe.height()).coerceAtLeast(1)
    if (right) params.x += previous - params.width
    surface.cornerRadius = collapsedHeight / 2f * (1f - progress) + dpF(16f) * progress
    val reveal = ((progress - 0.15f) / 0.85f).coerceIn(0f, 1f)
    val actionReveal = ((progress - 0.35f) / 0.65f).coerceIn(0f, 1f)
    val visible = if (progress > 0.02f) View.VISIBLE else View.GONE
    detailView.visibility = if (presentation?.detail.isNullOrEmpty()) View.GONE else visible
    divider.visibility = visible
    actions.visibility = visible
    detailView.alpha = reveal
    divider.alpha = reveal
    actions.alpha = actionReveal
    move(params.x, if (dragged && tracker != null) params.y else position.top(safe.top, safe.bottom, collapsedHeight))
  }

  private fun move(x: Int, y: Int) {
    params.x = x.coerceIn(safe.left, maxOf(safe.left, safe.right - params.width))
    params.y = y.coerceIn(safe.top, maxOf(safe.top, safe.bottom - params.height))
    if (attached) {
      try {
        windows.updateViewLayout(card, params)
      } catch (e: Exception) {
        dispose()
        failure(e)
      }
    }
  }

  private fun expand(value: Boolean) {
    if (exiting || !attached || value == expanded) return
    setConfirming(false)
    expanded = value
    presentation?.let { header.contentDescription = description(it) }
    snap?.cancel()
    morph?.cancel()
    val target = if (expanded) 1f else 0f
    if (!ValueAnimator.areAnimatorsEnabled()) {
      layout(target)
      return
    }
    morph = ValueAnimator.ofFloat(fraction, target).apply {
      duration = if (expanded) 195L else 155L
      interpolator = DecelerateInterpolator(1.8f)
      addUpdateListener { layout(it.animatedValue as Float) }
      start()
    }
  }

  @SuppressLint("ClickableViewAccessibility")
  private fun gesture(view: View, event: MotionEvent): Boolean {
    if (exiting || !attached) return false
    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
      measureSafeArea()
      snap?.cancel()
      if (morph?.isRunning == true) morph?.end()
      tracker?.recycle()
      tracker = VelocityTracker.obtain()
      startX = params.x
      startY = params.y
      downX = event.rawX
      downY = event.rawY
      dragged = false
    }
    val raw = MotionEvent.obtain(event)
    raw.offsetLocation(event.rawX - event.x, event.rawY - event.y)
    tracker?.addMovement(raw)
    raw.recycle()
    val dx = event.rawX - downX
    val dy = event.rawY - downY
    if (abs(dx) > slop || abs(dy) > slop || event.pointerCount > 1) dragged = true
    when (event.actionMasked) {
      MotionEvent.ACTION_MOVE ->
        if (dragged) move(startX + dx.roundToInt(), startY + dy.roundToInt())
      MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
        val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
        tracker?.computeCurrentVelocity(1000)
        val vx = if (cancelled) 0f else tracker?.xVelocity ?: 0f
        tracker?.recycle()
        tracker = null
        if (dragged) {
          if (!cancelled) move(startX + dx.roundToInt(), startY + dy.roundToInt())
          if (attached) dock(vx)
        } else if (!cancelled) view.performClick()
      }
    }
    return true
  }

  private fun dock(velocity: Float) {
    val side = dockRight(params.x + params.width / 2f, velocity, safe.exactCenterX())
    position = OverlayPosition.capture(owner, side, params.y, safe.top, safe.bottom, collapsedHeight)
    val end = if (right) safe.right - params.width else safe.left
    if (!ValueAnimator.areAnimatorsEnabled()) {
      move(end, params.y)
      return
    }
    snap = ValueAnimator.ofInt(params.x, end).apply {
      duration = 210L
      interpolator = DecelerateInterpolator(2.0f)
      addUpdateListener { move(it.animatedValue as Int, params.y) }
      start()
    }
  }

  fun dismiss() {
    if (!attached || exiting) return
    exiting = true
    morph?.cancel()
    snap?.cancel()
    setConfirming(false)
    card.animate().cancel()
    card.animate()
      .alpha(0f)
      .scaleX(.95f)
      .scaleY(.95f)
      .setDuration(120L)
      .setInterpolator(DecelerateInterpolator())
      .withEndAction { if (exiting) dispose() }
      .start()
  }

  fun dispose() {
    exiting = false
    morph?.cancel()
    snap?.cancel()
    setConfirming(false)
    card.animate().cancel()
    tracker?.recycle()
    tracker = null
    if (attached) runCatching { windows.removeViewImmediate(card) }
    attached = false
    expanded = false
    presentation = null
  }
}
