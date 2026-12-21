package dev.andcode.workbench

import android.graphics.Bitmap
import android.os.Build
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.andcode.core.Workspace
import kotlinx.coroutines.*
import java.io.File
import java.util.Locale

internal val LocalMediaWorkspace = staticCompositionLocalOf<(() -> Workspace)?> { null }
internal val LocalChatImageAction = staticCompositionLocalOf<((ChatMedia, File) -> Unit)?> { null }
private val dim = Color.Black.copy(alpha = .58f)
internal val LocalDraftDevice = staticCompositionLocalOf<dev.andcode.core.DeviceLibrary?> { null }

// Device paths come only from user-chosen draft references, never from reply links.
internal suspend fun ChatMedia.previewFile(
  context: android.content.Context, workspace: (() -> Workspace)?, device: dev.andcode.core.DeviceLibrary?,
): File {
  if (!dev.andcode.core.DeviceRef.isDevice(source)) return MessageMediaFiles.resolve(context, this, workspace)
  val ref = dev.andcode.core.DeviceRef.parse(source)
  return File(requireNotNull(device?.resolveFilePath(ref))).also { require(it.isFile) }
}


@Composable
internal fun MediaStrip(items: List<ChatMedia>, id: String, outgoing: Boolean = false) {
  if (items.isEmpty()) return
  var galleryIndex by remember(id, items) { mutableStateOf<Int?>(null) }
  val openPicture = LocalOpenPicture.current
  fun preview(index: Int) {
    if (openPicture != null && !items[index].video) openPicture(id, items, index)
    else galleryIndex = index
  }
  val body = if (outgoing) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge
  val imageWidth = with(androidx.compose.ui.platform.LocalDensity.current) { body.fontSize.toDp() * 8f }

  if (items.size == 1) {
    MediaTile(
      item = items.first(),
      tag = "$id-0",
      single = true,
      modifier = if (items.first().video) Modifier.fillMaxWidth() else Modifier.width(imageWidth),
      onOpenFullscreen = { preview(0) },
    )
  } else {
    LazyRow(
      modifier = Modifier.fillMaxWidth().testTag("media-strip-$id"),
      horizontalArrangement = Arrangement.spacedBy(8.dp, if (outgoing) Alignment.End else Alignment.Start),
      flingBehavior = ScrollableDefaults.flingBehavior(),
    ) {
      itemsIndexed(items, key = { index, item -> "$id-$index-${item.source}" }) { index, item ->
        MediaTile(
          item = item,
          tag = "$id-$index",
          single = false,
          modifier = if (item.video) Modifier.size(204.dp) else Modifier.size(imageWidth),
          badge = "${index + 1}/${items.size}",
          onOpenFullscreen = { preview(index) },
        )
      }
    }
  }

  val openAt = galleryIndex
  if (openAt != null && openAt in items.indices) {
    MediaGalleryFullscreenDialog(
      items = items,
      initialIndex = openAt,
      id = id,
      onDismiss = { galleryIndex = null },
    )
  }
}

@Composable
private fun MediaTile(
  item: ChatMedia,
  tag: String,
  single: Boolean,
  modifier: Modifier,
  badge: String? = null,
  onOpenFullscreen: () -> Unit,
) {
  val ctx = LocalContext.current.applicationContext
  val workspace = LocalMediaWorkspace.current
  var file by remember(item) { mutableStateOf<File?>(null) }
  var cover by remember(item) { mutableStateOf<MediaCover?>(null) }
  var failed by remember(item) { mutableStateOf(false) }
  var retry by remember(item) { mutableIntStateOf(0) }
  var inlinePlaying by remember(item) { mutableStateOf(false) }
  var saving by remember(item) { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val type = if (item.video) "视频" else "图片"
  val imageAction = LocalChatImageAction.current
  val dragState = LocalChatImageDrag.current
  val dropChatImage = LocalDropChatImage.current
  val minDragPx = with(LocalDensity.current) { 18.dp.toPx() }
  var tilePositionInRoot by remember { mutableStateOf(Offset.Zero) }

  LaunchedEffect(item, retry) {
    failed = false
    try {
      val local = withContext(Dispatchers.IO) { MessageMediaFiles.resolve(ctx, item, workspace) }
      file = local
      cover =
        withContext(Dispatchers.IO) {
          if (item.video) VideoFrames.cover(local, if (single) 840 else 640)
          else MediaCover(PhotoAttachments.decode(local, if (single) 640 else 480))
        }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      failed = true
    }
  }

  fun save(uri: android.net.Uri?) {
    val source = file ?: return
    if (saving) return
    saving = true
    scope.launch {
      try {
        withContext(Dispatchers.IO) {
          if (uri != null)
            requireNotNull(ctx.contentResolver.openOutputStream(uri, "w")).use {
              MessageMediaFiles.copy(source, it)
            }
          else if (Build.VERSION.SDK_INT >= 29) MessageMediaFiles.download(ctx, item, source)
        }
        Toast.makeText(
            ctx,
            if (uri == null) "已保存到 Download/AndCode" else "已保存",
            Toast.LENGTH_SHORT,
          )
          .show()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        Toast.makeText(ctx, "保存失败", Toast.LENGTH_SHORT).show()
      } finally {
        saving = false
      }
    }
  }

  val launcher =
    if (Build.VERSION.SDK_INT < 29)
      rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(item.mime)) { uri ->
        if (uri != null) save(uri)
      }
    else null
  val download: () -> Unit = { if (launcher == null) save(null) else launcher.launch(item.name) }
  val image = cover?.bitmap
  val ratio =
    if (image != null) (image.width.toFloat() / image.height).coerceIn(.78f, 2.15f)
    else if (item.video) 16f / 9 else 1.35f
  val containerModifier =
    (if (single) modifier.aspectRatio(ratio) else modifier)
      .clip(RoundedCornerShape(14.dp))
      .background(MaterialTheme.colorScheme.surfaceVariant)
      .border(
        0.5.dp,
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        RoundedCornerShape(14.dp),
      )
      .testTag("media-$tag")

  Box(
    containerModifier.onGloballyPositioned { tilePositionInRoot = it.positionInRoot() },
    contentAlignment = Alignment.Center,
  ) {
    val currentFile = file
    if (item.video && inlinePlaying && currentFile != null) {
      Box(
        Modifier.fillMaxSize()
          .background(Color.Black)
          .testTag("media-inline-player-$tag"),
        contentAlignment = Alignment.Center,
      ) {
        MoviePlayer(currentFile, tag = "media-inline-video-$tag")
        Row(
          Modifier.align(Alignment.TopEnd).padding(4.dp),
          horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          TextButton(
            onClick = {
              inlinePlaying = false
              onOpenFullscreen()
            },
            modifier = Modifier.testTag("media-expand-$tag"),
          ) {
            Text("全屏", color = Color.White, style = MaterialTheme.typography.labelSmall)
          }
          IconButton(
            onClick = { inlinePlaying = false },
            modifier = Modifier.size(36.dp).semantics { contentDescription = "停止播放" },
          ) {
            Box(
              Modifier.size(28.dp).background(dim, CircleShape),
              contentAlignment = Alignment.Center,
            ) {
              Glyph("close", Modifier.size(18.dp), Color.White)
            }
          }
        }
      }
    } else {
      val dragModifier =
        if (!item.video && currentFile != null && dragState != null && dropChatImage != null) {
          Modifier.pointerInput(item, currentFile, dragState, image) {
            detectDragGesturesAfterLongPress(
              onDragStart = { localOffset ->
                dragState.start(item, currentFile, image, tilePositionInRoot + localOffset)
              },
              onDrag = { change, dragAmount ->
                change.consume()
                dragState.move(dragAmount)
              },
              onDragEnd = {
                dragState.finish(
                  minDragPx = minDragPx,
                  onDropToComposer = { draggedItem, draggedFile -> dropChatImage(draggedItem, draggedFile) },
                  onTapLongPressFallback = { draggedItem, draggedFile -> imageAction?.invoke(draggedItem, draggedFile) },
                )
              },
              onDragCancel = { dragState.cancel() },
            )
          }
        } else Modifier
      Box(
        Modifier.fillMaxSize()
          .then(
            if (dragState != null && dropChatImage != null && !item.video && currentFile != null) {
              Modifier.clickable(
                role = Role.Button,
                onClickLabel = "预览$type",
              ) { if (file != null) onOpenFullscreen() else if (failed) retry++ }
                .then(dragModifier)
            } else {
              Modifier.combinedClickable(
                role = Role.Button,
                onClickLabel = "预览$type",
                onClick = { if (file != null) onOpenFullscreen() else if (failed) retry++ },
                onLongClick = if (!item.video && currentFile != null && imageAction != null) {
                  { imageAction(item, currentFile) }
                } else null,
              )
            }
          )
          .semantics { contentDescription = "预览$type" }
          .testTag("media-view-$tag"),
        contentAlignment = Alignment.Center,
      ) {
        when {
          image != null ->
            Image(
              image.asImageBitmap(),
              null,
              Modifier.fillMaxSize().testTag("media-cover-$tag"),
              contentScale = if (single) ContentScale.Fit else ContentScale.Crop,
            )
          failed ->
            Text(
              if (file == null) "无法加载，点击重试" else "暂无预览",
              style = MaterialTheme.typography.labelSmall,
            )
          else -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
        if (item.video && file != null) {
          Box(
            Modifier.size(50.dp)
              .background(dim, CircleShape)
              .clickable(role = Role.Button, onClickLabel = "主页面播放视频") {
                inlinePlaying = true
              }
              .testTag("media-inline-play-$tag"),
            contentAlignment = Alignment.Center,
          ) {
            Glyph("play", Modifier.size(26.dp), Color.White)
          }
          val secs = (cover?.durationMs ?: 0L) / 1000
          if (secs > 0)
            Text(
              String.format(Locale.ROOT, "%d:%02d", secs / 60, secs % 60),
              Modifier.align(Alignment.BottomStart)
                .padding(8.dp)
                .background(dim, RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
              color = Color.White,
              style = MaterialTheme.typography.labelSmall,
            )
        }
      }
      if (badge != null) {
        Text(
          badge,
          Modifier.align(Alignment.TopStart)
            .padding(8.dp)
            .background(dim, RoundedCornerShape(999.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp),
          color = Color.White,
          style = MaterialTheme.typography.labelSmall,
        )
      }
      if (item.artifactPath != null)
        Text(
          item.name,
          Modifier.align(if (item.video && badge == null) Alignment.TopStart else Alignment.BottomStart)
            .padding(start = 8.dp, end = 44.dp, top = 8.dp, bottom = 8.dp)
            .background(dim, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          color = Color.White,
          style = MaterialTheme.typography.labelSmall,
        )
      if (file != null)
        MediaDownload(
          type,
          saving,
          download,
          Modifier.align(Alignment.TopEnd).testTag("media-download-$tag"),
        )
    }
  }
}

@Composable
internal fun MediaGalleryFullscreenDialog(
  items: List<ChatMedia>,
  initialIndex: Int,
  id: String,
  onDismiss: () -> Unit,
  device: dev.andcode.core.DeviceLibrary? = null,
  replaceDraftMedia: Boolean = false,
) {
  val ctx = LocalContext.current.applicationContext
  val workspace = LocalMediaWorkspace.current
  val scope = rememberCoroutineScope()
  val pagerState =
    rememberPagerState(
      initialPage = initialIndex.coerceIn(0, items.lastIndex),
      pageCount = { items.size },
    )
  val currentIndex = pagerState.currentPage.coerceIn(0, items.lastIndex)
  val currentItem = items[currentIndex]
  val currentType = if (currentItem.video) "视频" else "图片"
  val resolvedFiles = remember(items) { mutableStateMapOf<Int, File>() }
  val failedPages = remember(items) { mutableStateMapOf<Int, Boolean>() }
  var saving by remember { mutableStateOf(false) }
  val imageAction = LocalChatImageAction.current
  val editSave = LocalChatImageEditSave.current
  var editingTarget by remember(items) { mutableStateOf<Pair<ChatMedia, File>?>(null) }

  editingTarget?.let { (editItem, editFile) ->
    ImageEditorDialog(
      sourceFile = editFile,
      title = "编辑图片",
      confirmLabel = if (replaceDraftMedia) "保存修改" else "添加到输入框",
      onDismiss = { editingTarget = null },
      onSave = { bytes, ext ->
        editingTarget = null
        editSave?.invoke(bytes, ext, if (replaceDraftMedia) editItem.source else null)
        onDismiss()
      },
    )
  }

  fun save(item: ChatMedia, source: File, uri: android.net.Uri?) {
    if (saving) return
    saving = true
    scope.launch {
      try {
        withContext(Dispatchers.IO) {
          if (uri != null)
            requireNotNull(ctx.contentResolver.openOutputStream(uri, "w")).use {
              MessageMediaFiles.copy(source, it)
            }
          else if (Build.VERSION.SDK_INT >= 29) MessageMediaFiles.download(ctx, item, source)
        }
        Toast.makeText(
            ctx,
            if (uri == null) "已保存到 Download/AndCode" else "已保存",
            Toast.LENGTH_SHORT,
          )
          .show()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        Toast.makeText(ctx, "保存失败", Toast.LENGTH_SHORT).show()
      } finally {
        saving = false
      }
    }
  }

  val launcher =
    if (Build.VERSION.SDK_INT < 29)
      rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(currentItem.mime)) {
        uri ->
        val currentFile = resolvedFiles[currentIndex]
        if (uri != null && currentFile != null) save(currentItem, currentFile, uri)
      }
    else null

  Dialog(
    onDismissRequest = onDismiss,
    properties =
      DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
  ) {
    Box(
      Modifier.fillMaxSize()
        .background(Color.Black)
        .safeDrawingPadding()
        .testTag("media-full-$id-$currentIndex")
    ) {
      HorizontalPager(
        state = pagerState,
        userScrollEnabled = items.size > 1,
        modifier = Modifier.fillMaxSize().testTag("media-full-pager-$id"),
      ) { page ->
        val item = items[page]
        val file = resolvedFiles[page]
        val failed = failedPages[page] == true
        LaunchedEffect(item, page, failed) {
          if (failed) return@LaunchedEffect
          if (resolvedFiles[page] == null) {
            failedPages[page] = false
            try {
              resolvedFiles[page] =
                withContext(Dispatchers.IO) { item.previewFile(ctx, workspace, device) }
            } catch (e: CancellationException) {
              throw e
            } catch (_: Exception) {
              failedPages[page] = true
            }
          }
        }
        Box(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
          when {
            file != null && item.video -> if (currentIndex == page) MoviePlayer(file) else Unit
            file != null ->
              ZoomImage(
                file = file,
                preview = null,
                onLongPress = imageAction?.let { act -> { act(item, file) } },
              )
            failed -> TextButton(onClick = { failedPages.remove(page) }) {
              Text("无法加载$currentType，点此重试", color = Color.White)
            }
            else -> CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
          }
        }
      }

      IconButton(
        onClick = onDismiss,
        modifier = Modifier.align(Alignment.TopStart).semantics { contentDescription = "关闭预览" },
      ) {
        Box(
          Modifier.size(34.dp).background(dim, CircleShape),
          contentAlignment = Alignment.Center,
        ) {
          Glyph("close", Modifier.size(22.dp), Color.White)
        }
      }


      resolvedFiles[currentIndex]?.let { activeFile ->
        Row(
          Modifier.align(Alignment.TopEnd).padding(end = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          if (!currentItem.video && editSave != null) {
            TextButton(
              onClick = { editingTarget = currentItem to activeFile },
              modifier = Modifier
                .background(dim, RoundedCornerShape(999.dp))
                .testTag("media-edit-button"),
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
              Text("编辑", color = Color.White, style = MaterialTheme.typography.labelMedium)
            }
          }
          MediaDownload(
            currentType,
            saving,
            { if (launcher == null) save(currentItem, activeFile, null) else launcher.launch(currentItem.name) },
            Modifier,
          )
        }
      }

      if (!currentItem.video || items.size > 1 || currentItem.artifactPath != null) {
        Column(
          Modifier.align(Alignment.BottomCenter).padding(horizontal = 20.dp, vertical = 14.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          if (currentItem.artifactPath != null) {
            Text(
              currentItem.name,
              color = Color.White.copy(alpha = 0.9f),
              style = MaterialTheme.typography.labelMedium,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.background(dim, RoundedCornerShape(999.dp))
                .padding(horizontal = 12.dp, vertical = 5.dp),
            )
          }
          if (!currentItem.video || items.size > 1) {
            Text(
              "${currentIndex + 1} / ${items.size}",
              color = Color.White,
              style = MaterialTheme.typography.labelMedium,
              modifier = Modifier.background(dim, RoundedCornerShape(999.dp))
                .padding(horizontal = 12.dp, vertical = 5.dp)
                .testTag("media-page-$id"),
            )
          }
        }
      }
    }
  }
}

@Composable
internal fun MediaFullscreenDialog(
  item: ChatMedia,
  file: File,
  preview: Bitmap?,
  tag: String,
  saving: Boolean,
  onDownload: () -> Unit,
  onDismiss: () -> Unit,
) {
  val type = if (item.video) "视频" else "图片"
  Dialog(
    onDismissRequest = onDismiss,
    properties =
      DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
  ) {
    Box(
      Modifier.fillMaxSize()
        .background(Color.Black)
        .safeDrawingPadding()
        .testTag("media-full-$tag")
    ) {
      val action = LocalChatImageAction.current
      val editSave = LocalChatImageEditSave.current
      var editing by remember(file) { mutableStateOf(false) }
      if (editing) {
        ImageEditorDialog(
          sourceFile = file,
          title = "编辑图片",
          confirmLabel = "添加到输入框",
          onDismiss = { editing = false },
          onSave = { bytes, ext ->
            editing = false
            editSave?.invoke(bytes, ext, null)
            onDismiss()
          },
        )
      }
      if (item.video) MoviePlayer(file) else ZoomImage(file, preview, action?.let { act -> { act(item, file) } })
      IconButton(
        onClick = onDismiss,
        modifier = Modifier.align(Alignment.TopStart).semantics { contentDescription = "关闭预览" },
      ) {
        Box(
          Modifier.size(34.dp).background(dim, CircleShape),
          contentAlignment = Alignment.Center,
        ) {
          Glyph("close", Modifier.size(22.dp), Color.White)
        }
      }
      Row(
        Modifier.align(Alignment.TopEnd).padding(end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        if (!item.video && editSave != null) {
          TextButton(
            onClick = { editing = true },
            modifier = Modifier
              .background(dim, RoundedCornerShape(999.dp))
              .testTag("media-edit-button"),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
          ) {
            Text("编辑", color = Color.White, style = MaterialTheme.typography.labelMedium)
          }
        }
        MediaDownload(type, saving, onDownload, Modifier)
      }
    }
  }
}

@Composable
internal fun StandaloneMediaPreviewDialog(item: ChatMedia, file: File, onDismiss: () -> Unit) {
  val ctx = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  var saving by remember { mutableStateOf(false) }
  val preview: Bitmap? = null
  fun save(uri: android.net.Uri?) {
    if (saving) return
    saving = true
    scope.launch {
      try {
        withContext(Dispatchers.IO) {
          if (uri != null)
            requireNotNull(ctx.contentResolver.openOutputStream(uri, "w")).use {
              MessageMediaFiles.copy(file, it)
            }
          else if (Build.VERSION.SDK_INT >= 29) MessageMediaFiles.download(ctx, item, file)
        }
        Toast.makeText(
            ctx,
            if (uri == null) "已保存到 Download/AndCode" else "已保存",
            Toast.LENGTH_SHORT,
          )
          .show()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        Toast.makeText(ctx, "保存失败", Toast.LENGTH_SHORT).show()
      } finally {
        saving = false
      }
    }
  }
  val launcher =
    if (Build.VERSION.SDK_INT < 29)
      rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(item.mime)) { uri ->
        if (uri != null) save(uri)
      }
    else null
  MediaFullscreenDialog(
    item,
    file,
    preview,
    "link-preview",
    saving,
    { if (launcher == null) save(null) else launcher.launch(item.name) },
    onDismiss,
  )
}

@Composable
private fun MediaDownload(
  type: String,
  busy: Boolean,
  click: () -> Unit,
  modifier: Modifier,
) {
  IconButton(
    enabled = !busy,
    onClick = click,
    modifier = modifier.size(48.dp).semantics { contentDescription = "下载$type" },
  ) {
    Box(
      Modifier.size(32.dp).background(dim, CircleShape),
      contentAlignment = Alignment.Center,
    ) {
      if (busy) CircularProgressIndicator(Modifier.size(18.dp), Color.White, strokeWidth = 2.dp)
      else Glyph("import", Modifier.size(20.dp), Color.White)
    }
  }
}

@Composable
private fun ZoomImage(
  file: File,
  preview: Bitmap?,
  onLongPress: (() -> Unit)? = null,
) {
  var zoom by remember(file) { mutableFloatStateOf(1f) }
  var pan by remember(file) { mutableStateOf(Offset.Zero) }
  var retry by remember(file) { mutableIntStateOf(0) }
  val decoded by key(file, retry) {
    produceState<Result<Bitmap>?>(null) {
      value = withContext(Dispatchers.IO) { runCatching { PhotoAttachments.decode(file,2048) } }
    }
  }
  val longClick by rememberUpdatedState(onLongPress)
  val bitmap = decoded?.getOrNull() ?: preview
  if (bitmap == null) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
      if (decoded == null) CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
      else TextButton(onClick = { retry++ }) { Text("图片无法预览，点此重试", color = Color.White) }
    }
    return
  }
  Image(
    bitmap.asImageBitmap(),
    "图片预览",
    Modifier.fillMaxSize()
      .pointerInput(file) {
        detectTapGestures(
          onLongPress = if (longClick == null) null else { _ -> longClick?.invoke() },
          onDoubleTap = {
            zoom = if (zoom > 1.05f) 1f else 2.5f
            pan = Offset.Zero
          }
        )
      }
      .pointerInput(file) {
        awaitEachGesture {
          awaitFirstDown(requireUnconsumed = false)
          var motion = Offset.Zero
          var transform = false
          var handOff = false
          do {
            val event = awaitPointerEvent()
            val count = event.changes.count { it.pressed }
            if (count == 0 || handOff) break
            val delta = event.calculatePan()
            motion += delta
            val next = (zoom * event.calculateZoom()).coerceIn(1f, 8f)
            val fit = minOf(size.width.toFloat()/bitmap.width, size.height.toFloat()/bitmap.height)
            val maxX = ((bitmap.width * fit * next - size.width)/2f).coerceAtLeast(0f)
            val maxY = ((bitmap.height * fit * next - size.height)/2f).coerceAtLeast(0f)
            if (count >= 2) transform = true
            if (!transform && motion.getDistance() > viewConfiguration.touchSlop) {
              val outward = if (motion.x < 0f) pan.x <= -maxX + 1f else pan.x >= maxX - 1f
              handOff = zoom <= 1.02f || (outward && kotlin.math.abs(motion.x) > kotlin.math.abs(motion.y))
              transform = !handOff
            }
            if (transform) {
              zoom = if (next <= 1.02f) 1f else next
              pan = if (zoom == 1f) Offset.Zero else Offset(
                (pan.x + delta.x).coerceIn(-maxX, maxX),
                (pan.y + delta.y).coerceIn(-maxY, maxY),
              )
              event.changes.forEach { it.consume() }
            }
          } while (event.changes.any { it.pressed })
        }
      }
      .graphicsLayer {
        scaleX = zoom
        scaleY = zoom
        translationX = pan.x
        translationY = pan.y
      },
    contentScale = ContentScale.Fit,
  )
}

@Composable
private fun MoviePlayer(file: File, tag: String = "media-video-player") {
  val context = LocalContext.current
  val player = remember(file, context) { VideoView(context) }
  var failure by remember { mutableStateOf(false) }
  var resume by remember { mutableStateOf(true) }
  Box(Modifier.fillMaxSize().testTag(tag), contentAlignment = Alignment.Center) {
    if (failure) Text("系统不支持此视频格式，可下载后打开", color = Color.White)
    else
      AndroidView(
        factory = { ctx ->
          player.apply {
            val controls = MediaController(ctx)
            setMediaController(controls)
            controls.setAnchorView(this)
            setOnErrorListener { _, _, _ ->
              failure = true
              true
            }
            setOnPreparedListener { controls.show(2500) }
            setVideoPath(file.path)
          }
        },
        modifier = Modifier.wrapContentSize(),
      )
  }
  LifecycleResumeEffect(player) {
    if (resume) player.start()
    onPauseOrDispose {
      resume = player.isPlaying
      player.pause()
    }
  }
  DisposableEffect(player) { onDispose { player.stopPlayback() } }
}
