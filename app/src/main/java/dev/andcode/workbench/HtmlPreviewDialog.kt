package dev.andcode.workbench

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.File
import android.webkit.WebResourceResponse
import dev.andcode.core.Workspace
import java.net.URLConnection

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun HtmlPreviewDialog(
  path: String,
  file: File,
  workspaceRoot: File?,
  onOpenSource: () -> Unit,
  onNotify: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  var reloadKey by remember { mutableIntStateOf(0) }
  val workspace = remember(workspaceRoot) { workspaceRoot?.let { Workspace(it) } }
  val host = remember(workspaceRoot) { "${java.util.UUID.randomUUID()}.invalid" }
  val page = remember(file, host) {
    Uri.Builder().scheme("https").authority(host).apply { path.split('/').forEach { appendPath(it) } }.build()
  }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
  ) {
    HighRefreshDialogWindow()
    Surface(
      modifier = Modifier.fillMaxSize().safeDrawingPadding().testTag("html-preview-dialog"),
      color = MaterialTheme.colorScheme.background,
    ) {
      Column(Modifier.fillMaxSize()) {
        Row(
          Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          IconButton(
            onClick = onDismiss,
            modifier = Modifier.semantics { contentDescription = "关闭网页预览" },
          ) {
            Glyph("close")
          }
          Column(Modifier.weight(1f)) {
            Text(
              path.substringAfterLast('/'),
              style = MaterialTheme.typography.titleSmall,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              "离线交互预览",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
            )
          }
          TextButton(onClick = { reloadKey++ }) { Text("刷新") }
          TextButton(
            onClick = {
              onDismiss()
              onOpenSource()
            }
          ) { Text("源码") }
        }
        HorizontalDivider()
        if (workspace == null) {
          Text("工作区不可用")
        } else {
            val webView = remember(context) { WebView(context) }
            DisposableEffect(webView) {
              onDispose {
                webView.stopLoading()
                webView.destroy()
              }
            }
            AndroidView(
              factory = {
                webView.apply {
                  settings.javaScriptEnabled = true
                  settings.domStorageEnabled = true
                  settings.builtInZoomControls = true
                  settings.displayZoomControls = false
                  settings.useWideViewPort = true
                  settings.loadWithOverviewMode = true
                  settings.allowFileAccess = false
                  settings.blockNetworkLoads = true
                  settings.allowContentAccess = false
                  settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                  webViewClient =
                    object : WebViewClient() {
                      private fun local(uri: Uri) = uri.scheme == "https" && uri.authority == host

                      // Stream HTML and relative assets from this project only, without granting file:// access.
                      override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                        val uri = request.url
                        return runCatching {
                          require(local(uri) && request.method == "GET")
                          val relative = requireNotNull(uri.path).removePrefix("/")
                          val resource = workspace.resolve(relative)
                          require(resource.isFile)
                          val mime = when (resource.extension.lowercase()) {
                            "htm", "html" -> "text/html"
                            "mjs", "js" -> "application/javascript"
                            "css" -> "text/css"
                            "svg" -> "image/svg+xml"
                            "json" -> "application/json"
                            else -> URLConnection.guessContentTypeFromName(resource.name) ?: "application/octet-stream"
                          }
                          val headers = mapOf("Cache-Control" to "no-store", "Content-Security-Policy" to
                            "default-src 'self' data: blob: 'unsafe-inline' 'unsafe-eval'; connect-src 'self'; form-action 'none'; object-src 'none'; worker-src 'none'")
                          WebResourceResponse(mime, if (mime.startsWith("text/")) "UTF-8" else null,
                            200, "OK", headers, resource.inputStream())
                        }.getOrElse {
                          WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(),
                            "无法加载工作区资源".byteInputStream())
                        }
                      }

                      override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val uri = request.url
                        if (local(uri)) return false
                        if (request.isForMainFrame && request.hasGesture() && uri.scheme in listOf("http", "https")) {
                          runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                          }.onFailure { onNotify("未找到可打开网页的应用") }
                        }
                        return true
                      }
                    }
                }
              },
              update = { view ->
                val tag = "$page:$reloadKey"
                if (view.tag != tag) {
                  view.tag = tag
                  view.loadUrl(page.toString())
                }
              },
              modifier = Modifier.fillMaxSize().testTag("html-preview-webview"),
            )
        }
      }
    }
  }
}
