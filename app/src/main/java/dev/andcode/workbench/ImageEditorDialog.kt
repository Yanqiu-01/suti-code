package dev.andcode.workbench

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path as ComposePath
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal enum class ImageEditTool(val label: String) {
  BRUSH("画笔"),
  TEXT("区域文字"),
  CROP("形状裁切"),
}

internal enum class CropShape(val label: String) {
  RECT("自由矩形"),
  SQUARE("1:1 方形"),
  ROUNDED("圆角矩形"),
  OVAL("圆形"),
}

internal data class NormalizedPoint(val x: Float, val y: Float)

internal data class NormalizedRect(
  val left: Float = 0f,
  val top: Float = 0f,
  val right: Float = 1f,
  val bottom: Float = 1f,
) {
  val width: Float get() = (right - left).coerceAtLeast(0f)
  val height: Float get() = (bottom - top).coerceAtLeast(0f)
  val isFull: Boolean get() = left <= 0.001f && top <= 0.001f && right >= 0.999f && bottom >= 0.999f
  fun normalized(): NormalizedRect {
    val l = min(left, right).coerceIn(0f, 1f)
    val r = max(left, right).coerceIn(0f, 1f)
    val t = min(top, bottom).coerceIn(0f, 1f)
    val b = max(top, bottom).coerceIn(0f, 1f)
    return NormalizedRect(l, t, r, b)
  }
}

internal data class BrushStroke(
  val points: List<NormalizedPoint>,
  val colorArgb: Int,
  val widthFraction: Float,
)

internal data class TextAnnotation(
  val id: String = java.util.UUID.randomUUID().toString(),
  val rect: NormalizedRect,
  val text: String,
  val colorArgb: Int,
)

internal data class ImageEditSpec(
  val strokes: List<BrushStroke> = emptyList(),
  val texts: List<TextAnnotation> = emptyList(),
  val cropRect: NormalizedRect = NormalizedRect(),
  val cropShape: CropShape = CropShape.RECT,
) {
  val hasEdits: Boolean
    get() = strokes.isNotEmpty() || texts.isNotEmpty() || !cropRect.isFull || cropShape != CropShape.RECT
}

/** Deterministic off-UI-thread renderer applying brush strokes, region text, and shape crop. */
internal fun renderEditedBitmap(source: Bitmap, spec: ImageEditSpec): Bitmap {
  val srcW = source.width.coerceAtLeast(1)
  val srcH = source.height.coerceAtLeast(1)
  val annotated = Bitmap.createBitmap(srcW, srcH, Bitmap.Config.ARGB_8888)
  val canvas = Canvas(annotated)
  canvas.drawBitmap(source, 0f, 0f, null)

  val shortSide = min(srcW, srcH).toFloat().coerceAtLeast(1f)
  for (stroke in spec.strokes) {
    if (stroke.points.isEmpty()) continue
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = stroke.colorArgb
      style = Paint.Style.STROKE
      strokeWidth = (stroke.widthFraction * shortSide).coerceAtLeast(2f)
      strokeCap = Paint.Cap.ROUND
      strokeJoin = Paint.Join.ROUND
    }
    if (stroke.points.size == 1) {
      val pt = stroke.points.first()
      canvas.drawPoint(pt.x * srcW, pt.y * srcH, paint)
    } else {
      val path = Path()
      val first = stroke.points.first()
      path.moveTo(first.x * srcW, first.y * srcH)
      for (i in 1 until stroke.points.size) {
        val pt = stroke.points[i]
        path.lineTo(pt.x * srcW, pt.y * srcH)
      }
      canvas.drawPath(path, paint)
    }
  }

  for (item in spec.texts) {
    val body = item.text.trim()
    if (body.isEmpty()) continue
    val box = item.rect.normalized()
    val left = (box.left * srcW).coerceIn(0f, (srcW - 8).coerceAtLeast(0).toFloat())
    val top = (box.top * srcH).coerceIn(0f, (srcH - 8).coerceAtLeast(0).toFloat())
    val right = (box.right * srcW).coerceIn(left + 8f, srcW.toFloat())
    val bottom = (box.bottom * srcH).coerceIn(top + 8f, srcH.toFloat())
    val rectF = RectF(left, top, right, bottom)
    val pad = (shortSide * 0.015f).coerceIn(6f, 24f)
    val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = android.graphics.Color.argb(168, 18, 18, 22)
      style = Paint.Style.FILL
    }
    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = item.colorArgb
      style = Paint.Style.STROKE
      strokeWidth = (shortSide * 0.004f).coerceIn(1.5f, 5f)
    }
    val radius = (shortSide * 0.018f).coerceIn(6f, 24f)
    canvas.drawRoundRect(rectF, radius, radius, bgPaint)
    canvas.drawRoundRect(rectF, radius, radius, borderPaint)

    val innerW = (rectF.width() - pad * 2f).toInt().coerceAtLeast(16)
    val textSizePx = ((rectF.height() * 0.30f).coerceIn(shortSide * 0.028f, shortSide * 0.09f))
    val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
      color = item.colorArgb
      textSize = textSizePx
      isFakeBoldText = true
    }
    val layout = StaticLayout.Builder.obtain(body, 0, body.length, textPaint, innerW)
      .setAlignment(Layout.Alignment.ALIGN_NORMAL)
      .setIncludePad(false)
      .build()
    canvas.save()
    canvas.clipRect(rectF.left + pad, rectF.top + pad, rectF.right - pad, rectF.bottom - pad)
    canvas.translate(rectF.left + pad, rectF.top + pad)
    layout.draw(canvas)
    canvas.restore()
  }

  val normCrop = spec.cropRect.normalized()
  val cropLeft = (normCrop.left * srcW).toInt().coerceIn(0, (srcW - 1).coerceAtLeast(0))
  val cropTop = (normCrop.top * srcH).toInt().coerceIn(0, (srcH - 1).coerceAtLeast(0))
  val cropRight = (normCrop.right * srcW).toInt().coerceIn(cropLeft + 1, srcW)
  val cropBottom = (normCrop.bottom * srcH).toInt().coerceIn(cropTop + 1, srcH)
  val outW = (cropRight - cropLeft).coerceAtLeast(1)
  val outH = (cropBottom - cropTop).coerceAtLeast(1)

  if (spec.cropShape == CropShape.RECT || spec.cropShape == CropShape.SQUARE) {
    val cropped = Bitmap.createBitmap(annotated, cropLeft, cropTop, outW, outH)
    if (cropped !== annotated) annotated.recycle()
    return cropped
  }

  val shaped = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
  val outCanvas = Canvas(shaped)
  val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }
  val bounds = RectF(0f, 0f, outW.toFloat(), outH.toFloat())
  when (spec.cropShape) {
    CropShape.OVAL -> outCanvas.drawOval(bounds, maskPaint)
    CropShape.ROUNDED -> {
      val r = min(outW, outH) * 0.14f
      outCanvas.drawRoundRect(bounds, r, r, maskPaint)
    }
    CropShape.RECT, CropShape.SQUARE -> outCanvas.drawRect(bounds, maskPaint)
  }
  val srcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
  }
  outCanvas.drawBitmap(
    annotated,
    android.graphics.Rect(cropLeft, cropTop, cropRight, cropBottom),
    android.graphics.Rect(0, 0, outW, outH),
    srcPaint,
  )
  annotated.recycle()
  return shaped
}

internal fun encodeEditedBitmap(bitmap: Bitmap): ByteArray {
  val out = ByteArrayOutputStream()
  bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
  return out.toByteArray()
}

private data class FitFrame(
  val left: Float,
  val top: Float,
  val width: Float,
  val height: Float,
) {
  val right: Float get() = left + width
  val bottom: Float get() = top + height
  fun toNormalized(pt: Offset): NormalizedPoint = NormalizedPoint(
    x = ((pt.x - left) / width.coerceAtLeast(1f)).coerceIn(0f, 1f),
    y = ((pt.y - top) / height.coerceAtLeast(1f)).coerceIn(0f, 1f),
  )
  fun toOffset(pt: NormalizedPoint): Offset = Offset(left + pt.x * width, top + pt.y * height)
}

private fun fitImageFrame(container: IntSize, imgW: Int, imgH: Int): FitFrame {
  if (container.width <= 0 || container.height <= 0 || imgW <= 0 || imgH <= 0) {
    return FitFrame(0f, 0f, 1f, 1f)
  }
  val cw = container.width.toFloat()
  val ch = container.height.toFloat()
  val scale = min(cw / imgW.toFloat(), ch / imgH.toFloat())
  val w = imgW * scale
  val h = imgH * scale
  return FitFrame((cw - w) / 2f, (ch - h) / 2f, w, h)
}

private enum class CropHandle { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, MOVE }

internal val LocalChatImageEditSave = staticCompositionLocalOf<((ByteArray, String, String?) -> Unit)?> { null }

@Composable
internal fun ImageEditorDialog(
  sourceFile: File,
  title: String = "编辑图片",
  confirmLabel: String = "完成",
  onDismiss: () -> Unit,
  onSave: (ByteArray, String) -> Unit,
) = androidx.compose.runtime.key(sourceFile) {
  // Batch editing reuses this call site. Reset the save lock and decoded bitmap together.
  val palette = remember {
    listOf(
      Color(0xFFFF4D4F),
      Color(0xFFFFA940),
      Color(0xFF40A9FF),
      Color(0xFF52C41A),
      Color(0xFFFFFFFF),
      Color(0xFF1F1F24),
    )
  }
  val strokeWidths = remember { listOf("细" to 0.008f, "中" to 0.016f, "粗" to 0.028f) }
  var tool by remember { mutableStateOf(ImageEditTool.BRUSH) }
  var selectedColor by remember { mutableStateOf(palette.first()) }
  var selectedWidth by remember { mutableFloatStateOf(strokeWidths[1].second) }
  var strokes by remember(sourceFile) { mutableStateOf<List<BrushStroke>>(emptyList()) }
  var texts by remember(sourceFile) { mutableStateOf<List<TextAnnotation>>(emptyList()) }
  var cropRect by remember(sourceFile) { mutableStateOf(NormalizedRect()) }
  var cropShape by remember(sourceFile) { mutableStateOf(CropShape.RECT) }
  var undoStack by remember(sourceFile) { mutableStateOf<List<ImageEditSpec>>(emptyList()) }

  var liveStroke by remember { mutableStateOf<BrushStroke?>(null) }
  var liveTextRect by remember { mutableStateOf<NormalizedRect?>(null) }
  var editingTextDraft by remember { mutableStateOf<TextAnnotation?>(null) }
  var saving by remember { mutableStateOf(false) }
  var containerSize by remember { mutableStateOf(IntSize.Zero) }

  val scope = rememberCoroutineScope()
  val bitmapState by produceState<Result<Bitmap>?>(null, sourceFile) {
    value = withContext(Dispatchers.IO) {
      runCatching { PhotoAttachments.decode(sourceFile, 2048) }
    }
  }

  fun pushUndo() {
    undoStack = (undoStack + ImageEditSpec(strokes, texts, cropRect, cropShape)).takeLast(24)
  }

  fun undo() {
    val prev = undoStack.lastOrNull() ?: return
    undoStack = undoStack.dropLast(1)
    strokes = prev.strokes
    texts = prev.texts
    cropRect = prev.cropRect
    cropShape = prev.cropShape
  }

  fun applyShapePreset(shape: CropShape, bmp: Bitmap?) {
    pushUndo()
    cropShape = shape
    if (shape == CropShape.SQUARE && bmp != null && bmp.width > 0 && bmp.height > 0) {
      val ratio = bmp.width.toFloat() / bmp.height.toFloat()
      cropRect = if (ratio >= 1f) {
        val w = (1f / ratio).coerceIn(0.2f, 1f)
        val margin = (1f - w) / 2f
        NormalizedRect(margin, 0f, 1f - margin, 1f)
      } else {
        val h = ratio.coerceIn(0.2f, 1f)
        val margin = (1f - h) / 2f
        NormalizedRect(0f, margin, 1f, 1f - margin)
      }
    }
  }

  Dialog(
    onDismissRequest = { if (!saving) onDismiss() },
    properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
  ) {
    Surface(
      color = Color(0xFF0E0F13),
      contentColor = Color.White,
      modifier = Modifier.fillMaxSize().safeDrawingPadding().testTag("image-editor-dialog"),
    ) {
      Column(Modifier.fillMaxSize()) {
        // Top action bar
        Row(
          Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          TextButton(
            enabled = !saving,
            onClick = onDismiss,
            modifier = Modifier.testTag("image-editor-cancel"),
          ) { Text("取消", color = Color.White.copy(alpha = 0.85f)) }
          Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            modifier = Modifier.weight(1f),
          )
          TextButton(
            enabled = !saving && undoStack.isNotEmpty(),
            onClick = ::undo,
            modifier = Modifier.testTag("image-editor-undo"),
          ) { Text("撤销", color = if (undoStack.isNotEmpty()) Color.White else Color.Gray) }
          FilledTonalButton(
            enabled = !saving && bitmapState?.isSuccess == true,
            onClick = {
              if (saving) return@FilledTonalButton
              val bmp = bitmapState?.getOrNull() ?: return@FilledTonalButton
              saving = true
              val spec = ImageEditSpec(strokes, texts, cropRect, cropShape)
              scope.launch {
                try {
                  val bytes = withContext(Dispatchers.IO) {
                    val outBmp = renderEditedBitmap(bmp, spec)
                    try { encodeEditedBitmap(outBmp) } finally {
                      if (outBmp !== bmp) outBmp.recycle()
                    }
                  }
                  onSave(bytes, "png")
                } catch (e: CancellationException) {
                  throw e
                } catch (_: Exception) {
                  saving = false
                }
              }
            },
            modifier = Modifier.testTag("image-editor-save"),
          ) {
            if (saving) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else Text(confirmLabel)
          }
        }

        // Main canvas area
        Box(
          Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            .onSizeChanged { containerSize = it },
          contentAlignment = Alignment.Center,
        ) {
          val result = bitmapState
          when {
            result == null -> CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
            result.isFailure -> Text("无法加载图片进行编辑", color = Color.White.copy(alpha = 0.8f))
            else -> {
              val bmp = result.getOrThrow()
              val frame = remember(containerSize, bmp.width, bmp.height) {
                fitImageFrame(containerSize, bmp.width, bmp.height)
              }
              var activeCropHandle by remember { mutableStateOf<CropHandle?>(null) }
              var dragOriginRect by remember { mutableStateOf(NormalizedRect()) }
              var dragStartNorm by remember { mutableStateOf(NormalizedPoint(0f, 0f)) }

              Box(
                Modifier.fillMaxSize().pointerInput(tool, selectedColor, selectedWidth, cropShape, frame) {
                  detectDragGestures(
                    onDragStart = { start ->
                      val norm = frame.toNormalized(start)
                      when (tool) {
                        ImageEditTool.BRUSH -> {
                          liveStroke = BrushStroke(listOf(norm), selectedColor.toArgb(), selectedWidth)
                        }
                        ImageEditTool.TEXT -> {
                          liveTextRect = NormalizedRect(norm.x, norm.y, norm.x, norm.y)
                        }
                        ImageEditTool.CROP -> {
                          pushUndo()
                          dragOriginRect = cropRect
                          dragStartNorm = norm
                          val r = cropRect.normalized()
                          val tol = 0.08f
                          activeCropHandle = when {
                            abs(norm.x - r.left) < tol && abs(norm.y - r.top) < tol -> CropHandle.TOP_LEFT
                            abs(norm.x - r.right) < tol && abs(norm.y - r.top) < tol -> CropHandle.TOP_RIGHT
                            abs(norm.x - r.left) < tol && abs(norm.y - r.bottom) < tol -> CropHandle.BOTTOM_LEFT
                            abs(norm.x - r.right) < tol && abs(norm.y - r.bottom) < tol -> CropHandle.BOTTOM_RIGHT
                            else -> CropHandle.MOVE
                          }
                        }
                      }
                    },
                    onDrag = { change, _ ->
                      change.consume()
                      val norm = frame.toNormalized(change.position)
                      when (tool) {
                        ImageEditTool.BRUSH -> {
                          liveStroke = liveStroke?.let { it.copy(points = it.points + norm) }
                        }
                        ImageEditTool.TEXT -> {
                          liveTextRect = liveTextRect?.copy(right = norm.x, bottom = norm.y)
                        }
                        ImageEditTool.CROP -> {
                          val minSize = 0.12f
                          val cur = cropRect.normalized()
                          val next = when (activeCropHandle) {
                            CropHandle.TOP_LEFT -> cur.copy(
                              left = norm.x.coerceIn(0f, cur.right - minSize),
                              top = norm.y.coerceIn(0f, cur.bottom - minSize),
                            )
                            CropHandle.TOP_RIGHT -> cur.copy(
                              right = norm.x.coerceIn(cur.left + minSize, 1f),
                              top = norm.y.coerceIn(0f, cur.bottom - minSize),
                            )
                            CropHandle.BOTTOM_LEFT -> cur.copy(
                              left = norm.x.coerceIn(0f, cur.right - minSize),
                              bottom = norm.y.coerceIn(cur.top + minSize, 1f),
                            )
                            CropHandle.BOTTOM_RIGHT -> cur.copy(
                              right = norm.x.coerceIn(cur.left + minSize, 1f),
                              bottom = norm.y.coerceIn(cur.top + minSize, 1f),
                            )
                            CropHandle.MOVE, null -> {
                              val dx = norm.x - dragStartNorm.x
                              val dy = norm.y - dragStartNorm.y
                              val w = dragOriginRect.width
                              val h = dragOriginRect.height
                              val nl = (dragOriginRect.left + dx).coerceIn(0f, 1f - w)
                              val nt = (dragOriginRect.top + dy).coerceIn(0f, 1f - h)
                              NormalizedRect(nl, nt, nl + w, nt + h)
                            }
                          }
                          cropRect = next
                        }
                      }
                    },
                    onDragEnd = {
                      when (tool) {
                        ImageEditTool.BRUSH -> {
                          liveStroke?.let { s ->
                            pushUndo()
                            strokes = strokes + s
                          }
                          liveStroke = null
                        }
                        ImageEditTool.TEXT -> {
                          val box = liveTextRect?.normalized()
                          liveTextRect = null
                          if (box != null) {
                            val adjusted = if (box.width < 0.12f || box.height < 0.08f) {
                              val l = (box.left - 0.18f).coerceIn(0.04f, 0.56f)
                              val t = (box.top - 0.06f).coerceIn(0.04f, 0.78f)
                              NormalizedRect(l, t, (l + 0.42f).coerceAtMost(0.96f), (t + 0.18f).coerceAtMost(0.96f))
                            } else box
                            editingTextDraft = TextAnnotation(
                              rect = adjusted,
                              text = "",
                              colorArgb = selectedColor.toArgb(),
                            )
                          }
                        }
                        ImageEditTool.CROP -> activeCropHandle = null
                      }
                    },
                    onDragCancel = {
                      liveStroke = null
                      liveTextRect = null
                      activeCropHandle = null
                    },
                  )
                }
              ) {
                Image(
                  bmp.asImageBitmap(),
                  contentDescription = "编辑画布",
                  contentScale = ContentScale.Fit,
                  modifier = Modifier.fillMaxSize(),
                )
                ComposeCanvas(Modifier.fillMaxSize()) {
                  val shortSide = min(frame.width, frame.height).coerceAtLeast(1f)
                  val allStrokes = if (liveStroke != null) strokes + liveStroke!! else strokes
                  for (s in allStrokes) {
                    if (s.points.isEmpty()) continue
                    val w = (s.widthFraction * shortSide).coerceAtLeast(3f)
                    val col = Color(s.colorArgb)
                    if (s.points.size == 1) {
                      drawCircle(col, radius = w / 2f, center = frame.toOffset(s.points.first()))
                    } else {
                      val p = ComposePath().apply {
                        val f = frame.toOffset(s.points.first())
                        moveTo(f.x, f.y)
                        for (i in 1 until s.points.size) {
                          val pt = frame.toOffset(s.points[i])
                          lineTo(pt.x, pt.y)
                        }
                      }
                      drawPath(p, col, style = Stroke(width = w, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                  }

                  // Existing text boxes outline
                  for (item in texts) {
                    val r = item.rect.normalized()
                    val tl = frame.toOffset(NormalizedPoint(r.left, r.top))
                    val br = frame.toOffset(NormalizedPoint(r.right, r.bottom))
                    val sz = Size((br.x - tl.x).coerceAtLeast(8f), (br.y - tl.y).coerceAtLeast(8f))
                    drawRoundRect(
                      color = Color(0xA8121216),
                      topLeft = tl,
                      size = sz,
                      cornerRadius = CornerRadius(12f, 12f),
                    )
                    drawRoundRect(
                      color = Color(item.colorArgb),
                      topLeft = tl,
                      size = sz,
                      cornerRadius = CornerRadius(12f, 12f),
                      style = Stroke(width = 2.5f),
                    )
                  }

                  // Live dragged text selection box
                  liveTextRect?.normalized()?.let { r ->
                    val tl = frame.toOffset(NormalizedPoint(r.left, r.top))
                    val br = frame.toOffset(NormalizedPoint(r.right, r.bottom))
                    drawRect(
                      color = selectedColor.copy(alpha = 0.18f),
                      topLeft = tl,
                      size = Size((br.x - tl.x).coerceAtLeast(4f), (br.y - tl.y).coerceAtLeast(4f)),
                    )
                    drawRect(
                      color = selectedColor,
                      topLeft = tl,
                      size = Size((br.x - tl.x).coerceAtLeast(4f), (br.y - tl.y).coerceAtLeast(4f)),
                      style = Stroke(width = 3f),
                    )
                  }

                  // Crop overlay
                  if (tool == ImageEditTool.CROP || !cropRect.isFull || cropShape != CropShape.RECT) {
                    val r = cropRect.normalized()
                    val tl = frame.toOffset(NormalizedPoint(r.left, r.top))
                    val br = frame.toOffset(NormalizedPoint(r.right, r.bottom))
                    val cw = (br.x - tl.x).coerceAtLeast(8f)
                    val ch = (br.y - tl.y).coerceAtLeast(8f)
                    val mask = Color.Black.copy(alpha = 0.56f)
                    drawRect(mask, Offset(frame.left, frame.top), Size(frame.width, (tl.y - frame.top).coerceAtLeast(0f)))
                    drawRect(mask, Offset(frame.left, br.y), Size(frame.width, (frame.bottom - br.y).coerceAtLeast(0f)))
                    drawRect(mask, Offset(frame.left, tl.y), Size((tl.x - frame.left).coerceAtLeast(0f), ch))
                    drawRect(mask, Offset(br.x, tl.y), Size((frame.right - br.x).coerceAtLeast(0f), ch))

                    when (cropShape) {
                      CropShape.OVAL -> drawOval(Color.White, tl, Size(cw, ch), style = Stroke(width = 3f))
                      CropShape.ROUNDED -> {
                        val cr = min(cw, ch) * 0.14f
                        drawRoundRect(Color.White, tl, Size(cw, ch), CornerRadius(cr, cr), style = Stroke(width = 3f))
                      }
                      else -> drawRect(Color.White, tl, Size(cw, ch), style = Stroke(width = 3f))
                    }
                    if (tool == ImageEditTool.CROP) {
                      val handleR = 11f
                      listOf(tl, Offset(br.x, tl.y), Offset(tl.x, br.y), br).forEach { corner ->
                        drawCircle(Color.White, radius = handleR, center = corner)
                        drawCircle(Color(0xFF0E0F13), radius = handleR * 0.45f, center = corner)
                      }
                    }
                  }
                }

                // Interactive text labels rendered over the boxes so user sees exact text & can tap to edit
                val density = androidx.compose.ui.platform.LocalDensity.current
                texts.forEach { item ->
                  val r = item.rect.normalized()
                  val tl = frame.toOffset(NormalizedPoint(r.left, r.top))
                  val br = frame.toOffset(NormalizedPoint(r.right, r.bottom))
                  val leftDp = with(density) { tl.x.toDp() }
                  val topDp = with(density) { tl.y.toDp() }
                  val wDp = with(density) { (br.x - tl.x).coerceAtLeast(24f).toDp() }
                  val hDp = with(density) { (br.y - tl.y).coerceAtLeast(24f).toDp() }
                  Box(
                    Modifier.align(Alignment.TopStart)
                      .offset(x = leftDp, y = topDp)
                      .size(wDp, hDp)
                      .clickable { editingTextDraft = item }
                      .padding(horizontal = 6.dp, vertical = 4.dp),
                  ) {
                    Text(
                      item.text,
                      color = Color(item.colorArgb),
                      style = MaterialTheme.typography.labelMedium,
                      fontWeight = FontWeight.SemiBold,
                    )
                  }
                }
              }
            }
          }
        }

        // Contextual sub-controls per tool
        Column(
          Modifier.fillMaxWidth().background(Color(0xFF171920)).padding(horizontal = 12.dp, vertical = 10.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          when (tool) {
            ImageEditTool.BRUSH -> {
              Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  palette.forEach { col ->
                    val active = col == selectedColor
                    Box(
                      Modifier.size(26.dp).clip(CircleShape).background(col)
                        .border(if (active) 2.5.dp else 1.dp, if (active) Color(0xFF40A9FF) else Color.White.copy(alpha = 0.4f), CircleShape)
                        .clickable { selectedColor = col }
                    )
                  }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  strokeWidths.forEach { (label, frac) ->
                    val active = abs(selectedWidth - frac) < 0.001f
                    FilterChip(
                      selected = active,
                      onClick = { selectedWidth = frac },
                      label = { Text(label) },
                    )
                  }
                }
              }
            }
            ImageEditTool.TEXT -> {
              Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Text(
                  "在图片上框选区域输入文字，点文字框可修改",
                  style = MaterialTheme.typography.labelSmall,
                  color = Color.White.copy(alpha = 0.78f),
                  modifier = Modifier.weight(1f),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  palette.take(5).forEach { col ->
                    val active = col == selectedColor
                    Box(
                      Modifier.size(22.dp).clip(CircleShape).background(col)
                        .border(if (active) 2.dp else 1.dp, if (active) Color(0xFF40A9FF) else Color.White.copy(alpha = 0.4f), CircleShape)
                        .clickable { selectedColor = col }
                    )
                  }
                }
              }
            }
            ImageEditTool.CROP -> {
              Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                CropShape.entries.forEach { shape ->
                  FilterChip(
                    selected = cropShape == shape,
                    onClick = { applyShapePreset(shape, bitmapState?.getOrNull()) },
                    label = { Text(shape.label) },
                    modifier = Modifier.testTag("crop-shape-${shape.name.lowercase()}"),
                  )
                }
                TextButton(
                  onClick = {
                    pushUndo()
                    cropRect = NormalizedRect()
                    cropShape = CropShape.RECT
                  },
                ) { Text("重置裁切") }
              }
            }
          }

          // Primary tool switcher
          Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
          ) {
            ImageEditTool.entries.forEach { item ->
              val selected = tool == item
              FilledTonalButton(
                onClick = { tool = item },
                colors = ButtonDefaults.filledTonalButtonColors(
                  containerColor = if (selected) MaterialTheme.colorScheme.primary else Color(0xFF252834),
                  contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else Color.White.copy(alpha = 0.85f),
                ),
                modifier = Modifier.testTag("image-editor-tool-${item.name.lowercase()}"),
              ) {
                Text(item.label)
              }
            }
          }
        }
      }
    }
  }

  editingTextDraft?.let { draft ->
    var input by remember(draft.id) { mutableStateOf(draft.text) }
    val existing = texts.any { it.id == draft.id }
    Dialog(onDismissRequest = { editingTextDraft = null }) {
      Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().testTag("image-text-input-dialog"),
      ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
          Text("区域文字", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
          Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
          ) {
            BasicTextField(
              value = input,
              onValueChange = { input = it.take(240) },
              textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
              cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
              minLines = 2,
              maxLines = 5,
              modifier = Modifier.fillMaxWidth().padding(12.dp).testTag("image-region-text-field")
                .semantics { contentDescription = "区域文字内容" },
              decorationBox = { inner ->
                Box {
                  if (input.isEmpty()) Text("输入标注文字…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                  inner()
                }
              },
            )
          }
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            if (existing) {
              TextButton(
                onClick = {
                  pushUndo()
                  texts = texts.filterNot { it.id == draft.id }
                  editingTextDraft = null
                },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
              ) { Text("删除") }
            } else {
              Spacer(Modifier.width(1.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              TextButton(onClick = { editingTextDraft = null }) { Text("取消") }
              FilledTonalButton(
                onClick = {
                  val clean = input.trim()
                  if (clean.isNotEmpty()) {
                    pushUndo()
                    val updated = draft.copy(text = clean, colorArgb = selectedColor.toArgb())
                    texts = if (existing) texts.map { if (it.id == draft.id) updated else it } else texts + updated
                  }
                  editingTextDraft = null
                },
                modifier = Modifier.testTag("image-region-text-confirm"),
              ) { Text("确定") }
            }
          }
        }
      }
    }
  }
}
