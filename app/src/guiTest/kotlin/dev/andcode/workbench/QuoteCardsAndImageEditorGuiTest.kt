package dev.andcode.workbench

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.*
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "zh-rCN-w393dp-h810dp")
@ConscryptMode(ConscryptMode.Mode.OFF)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class QuoteCardsAndImageEditorGuiTest {
 @get:Rule val ui = createComposeRule()

 @Test
 fun multipleQuoteCardsAnnotateIndividuallyWithoutOptionalHintAndRenderAsCardsAfterSend() {
  val project = Rows.Project().apply { id = "p1"; name = "测试" }
  val task = Rows.Task().apply { id = "t1"; projectId = "p1"; state = "COMPLETED"; prompt = "测试" }
  val token = "p1\u0000t1"
  val entries = listOf(
   QuoteEntry(id = "q1", text = "第一条摘录内容"),
   QuoteEntry(id = "q2", text = "第二条摘录内容"),
  )
  val state = mutableStateOf(
   WorkbenchUi(
    project = project,
    task = task,
    quotedOwnerToken = token,
    quotedEntries = entries,
   )
  )
  val sentMessages = mutableListOf<String>()
  val actions = ThreadActions(
   newConversation = {}, openTask = {}, setDraft = {},
   toggleReference = {}, selectProfile = {}, submitTask = {},
   cancelTask = {}, reviewPatch = {}, compactContext = {}, deleteConversation = {}, setReferences = {},
   setQuoteEntryFeedback = { _, id, text ->
    state.value = state.value.copy(
     quotedEntries = state.value.quotedEntries.map { if (it.id == id) it.copy(feedback = text) else it }
    )
   },
   removeQuoteEntry = { _, id ->
    state.value = state.value.copy(
     quotedEntries = state.value.quotedEntries.filterNot { it.id == id }
    )
   },
   submitQuoted = {
    val s = state.value
    val q = requireNotNull(s.activeChatQuote)
    val body = quotedMessageBody(q.entries, s.draft)
    sentMessages += body
    val userEvent = Rows.Event().apply {
     id = "u-sent"
     taskId = "t1"
     kind = "user"
     title = "用户"
     detail = body
     status = "COMPLETED"
    }
    state.value = s.withoutSubmittedQuote(q).copy(events = listOf(userEvent))
   },
  )

  ui.setContent { MaterialTheme { ThreadView(s = state.value, actions = actions, onManageConnections = {}) } }
  ui.onNodeWithTag("composer-quote-deck").assertIsDisplayed()
  ui.onNodeWithText("可留空", substring = true).assertDoesNotExist()

  // Tap first card -> focus dialog -> write annotation 1
  ui.onNodeWithTag("composer-quote-chip").performClick()
  ui.onNodeWithTag("quote-focus-dialog").assertIsDisplayed()
  ui.onNodeWithText("可留空", substring = true).assertDoesNotExist()
  ui.onNodeWithTag("composer-quote-feedback").performTextInput("批注一")
  // Switch to second card inside focus dialog -> write annotation 2
  ui.onNodeWithTag("quote-focus-next").performClick()
  ui.onNodeWithTag("composer-quote-feedback").performTextInput("批注二")
  ui.onNodeWithTag("quote-focus-done").performClick()

  // Send and verify user bubble renders persistent cards instead of falling back to raw plain text
  ui.onNodeWithContentDescription("发送批注").performClick()
  ui.onNodeWithTag("sent-quote-cards-u-sent").assertIsDisplayed()
  ui.onNodeWithTag("sent-quote-card-u-sent-0").assertIsDisplayed()
  ui.onNodeWithTag("sent-quote-card-u-sent-1").assertIsDisplayed()
  assertEquals(1, sentMessages.size)
  assertTrue(sentMessages.first().contains("批注：批注一"))
  assertTrue(sentMessages.first().contains("批注：批注二"))
 }

 @Test
 fun imageDragControllerDropsIntoComposerAndFallsBackWhenNotDragged() {
  val controller = ChatImageDragState()
  controller.composerBounds = Rect(0f, 800f, 1080f, 1000f)
  val item = ChatMedia("/@photo/a.png", stored = true)
  val file = File("/tmp/a.png")
  var dropped = 0
  var fallback = 0

  controller.start(item, file, null, Offset(200f, 300f))
  controller.move(Offset(0f, 560f))
  assertTrue(controller.hoveringComposer)
  controller.finish(minDragPx = 30f, onDropToComposer = { _, _ -> dropped++ }, onTapLongPressFallback = { _, _ -> fallback++ })
  assertEquals(1, dropped)
  assertEquals(0, fallback)

  controller.start(item, file, null, Offset(200f, 300f))
  controller.move(Offset(4f, 4f))
  assertFalse(controller.hoveringComposer)
  controller.finish(minDragPx = 30f, onDropToComposer = { _, _ -> dropped++ }, onTapLongPressFallback = { _, _ -> fallback++ })
  assertEquals(1, dropped)
  assertEquals(1, fallback)
 }

 @Test
 fun imageEditorRendersAllCropShapesAndEncodesPng() {
  val source = Bitmap.createBitmap(200, 160, Bitmap.Config.ARGB_8888)
  source.eraseColor(Color.WHITE)
  try {
   for (shape in CropShape.entries) {
    val spec = ImageEditSpec(
     strokes = listOf(
      BrushStroke(
       points = listOf(NormalizedPoint(0.25f, 0.5f), NormalizedPoint(0.75f, 0.5f)),
       colorArgb = Color.RED,
       widthFraction = 0.05f,
      )
     ),
     texts = listOf(
      TextAnnotation(
       rect = NormalizedRect(0.2f, 0.2f, 0.8f, 0.4f),
       text = "标注文字",
       colorArgb = Color.YELLOW,
      )
     ),
     cropRect = NormalizedRect(0.1f, 0.1f, 0.9f, 0.9f),
     cropShape = shape,
    )
    val out = renderEditedBitmap(source, spec)
    try {
     assertEquals(160, out.width)
     assertEquals(128, out.height)
     assertFalse(out.isRecycled)
     val png = encodeEditedBitmap(out)
     assertTrue("shape=$shape should produce non-empty PNG", png.isNotEmpty())
    } finally {
     out.recycle()
    }
   }
  } finally {
   source.recycle()
  }
 }

 @Test
 fun imageEditorDialogSwitchesToolsAndSaves() {
  val tmp = File.createTempFile("editor-test-", ".png")
  try {
   javax.imageio.ImageIO.write(
    java.awt.image.BufferedImage(120, 90, java.awt.image.BufferedImage.TYPE_INT_RGB),
    "png",
    tmp,
   )
   var savedBytes: ByteArray? = null
   var savedExt = ""
   ui.setContent {
    MaterialTheme {
     ImageEditorDialog(
      sourceFile = tmp,
      onDismiss = {},
      onSave = { bytes, ext ->
       savedBytes = bytes
       savedExt = ext
      },
     )
    }
   }
   ui.onNodeWithTag("image-editor-dialog").assertIsDisplayed()
   ui.onNodeWithTag("image-editor-tool-brush").performClick()
   ui.onNodeWithTag("image-editor-tool-text").performClick()
   ui.onNodeWithTag("image-editor-tool-crop").performClick()
   ui.onNodeWithTag("crop-shape-oval").performClick()
   ui.onNodeWithTag("crop-shape-rounded").performClick()
   ui.onNodeWithTag("crop-shape-square").performClick()
   ui.waitUntil(5000) {
    ui.onAllNodesWithTag("image-editor-save").fetchSemanticsNodes().isNotEmpty()
   }
   ui.onNodeWithTag("image-editor-save").performClick()
   ui.waitUntil(5000) { savedBytes != null }
   assertEquals("png", savedExt)
   assertTrue(savedBytes!!.isNotEmpty())
  } finally {
   tmp.delete()
  }
 }
}
