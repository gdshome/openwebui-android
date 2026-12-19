package com.example.openwebuichat.ui

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONObject

/** Code blocks that can be shown as a working page: HTML and SVG. */
internal fun isPreviewable(language: String, code: String): Boolean {
    val lang = language.lowercase()
    if (lang in setOf("html", "htm", "xhtml", "svg")) return true
    val start = code.trimStart().take(20).lowercase()
    return lang.isBlank() && (start.startsWith("<!doctype html") || start.startsWith("<html") || start.startsWith("<svg"))
}

/** Wraps SVG or an HTML fragment so it shows nicely on a phone. */
private fun previewPage(language: String, code: String): String {
    val trimmed = code.trim()
    val isSvg = language.equals("svg", true) || trimmed.startsWith("<svg", true)
    return when {
        isSvg -> """<!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1">
            <style>html,body{margin:0;min-height:100%;background:#fff}body{display:flex;align-items:center;justify-content:center}
            svg{max-width:100%;height:auto}</style></head><body>$trimmed</body></html>"""
        trimmed.contains("<html", true) -> trimmed
        else -> """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"></head>
            <body>$trimmed</body></html>"""
    }
}

/**
 * A web view for model-written pages: scripts run (so interactive previews work), but it
 * can't read the phone's files and has no link to the app.
 */
@SuppressLint("SetJavaScriptEnabled")
private fun sandboxedWebView(context: android.content.Context): WebView = WebView(context).apply {
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.setGeolocationEnabled(false)
    settings.javaScriptCanOpenWindowsAutomatically = false
    settings.setSupportMultipleWindows(false)
    webChromeClient = WebChromeClient()
    webViewClient = object : WebViewClient() {
        // Links open inside the preview rather than handing off to other apps.
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val scheme = request.url.scheme.orEmpty()
            return scheme != "http" && scheme != "https" && scheme != "about" && scheme != "data"
        }
    }
}

/** Full-screen live preview of an HTML or SVG code block. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HtmlPreviewDialog(language: String, code: String, onDismiss: () -> Unit) {
    var reloads by remember { mutableIntStateOf(0) }
    val page = remember(code, language) { previewPage(language, code) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(if (language.equals("svg", true)) "SVG preview" else "Preview") },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "Close") }
                    },
                    actions = {
                        IconButton(onClick = { reloads++ }) { Icon(Icons.Default.Refresh, contentDescription = "Reload") }
                    },
                )
            },
        ) { padding ->
            AndroidView(
                factory = { ctx ->
                    sandboxedWebView(ctx).apply {
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                    }
                },
                update = { view ->
                    // Reload when the page or the reload count changes.
                    val key = "$reloads:${page.hashCode()}"
                    if (view.tag != key) {
                        view.tag = key
                        view.loadDataWithBaseURL("https://preview.invalid/", page, "text/html", "utf-8", null)
                    }
                },
                onRelease = { it.destroy() },
                modifier = Modifier.fillMaxSize().padding(padding),
            )
        }
    }
}

private fun mermaidPage(code: String, dark: Boolean, background: Int, report: Boolean): String {
    val bg = String.format("#%06X", background and 0xFFFFFF)
    // A JavaScript string; "</" is split so the code can't end the <script> early.
    val source = JSONObject.quote(code).replace("</", "<\\/")
    val theme = if (dark) "dark" else "default"
    val hooks = if (report) "window.Android" else "null"
    return """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1${if (report) ", maximum-scale=1" else ""}">
<style>html,body{margin:0;padding:0;background:$bg}#d{display:flex;justify-content:center;padding:4px}
#d svg{max-width:100%;height:auto}</style>
<script src="https://cdn.jsdelivr.net/npm/mermaid@11/dist/mermaid.min.js"></script></head>
<body><div id="d"></div><script>
var A = $hooks;
function size(){ if (A) A.height(Math.ceil(document.getElementById('d').getBoundingClientRect().height)); }
(async function(){
  try {
    if (!window.mermaid) throw new Error("Couldn't load the diagram drawer (no internet?)");
    mermaid.initialize({ startOnLoad: false, theme: '$theme', securityLevel: 'strict' });
    var r = await mermaid.render('m' + Date.now(), $source);
    document.getElementById('d').innerHTML = r.svg;
    if (A) A.done(true, '');
  } catch (e) {
    if (A) A.done(false, String((e && e.message) || e));
  }
  size();
  window.addEventListener('resize', size);
})();
</script></body></html>"""
}

/** Receives the diagram's height and result from the page. */
private class MermaidBridge(val onHeight: (Int) -> Unit, val onDone: (Boolean, String) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    @JavascriptInterface fun height(px: Int) { main.post { onHeight(px) } }
    @JavascriptInterface fun done(ok: Boolean, message: String) { main.post { onDone(ok, message) } }
}

/**
 * A ```mermaid block drawn as a diagram (it needs internet to load the drawing library).
 * "Code" shows the source; if drawing fails, the code is shown with the reason.
 */
@SuppressLint("JavascriptInterface")
@Composable
internal fun MermaidBlock(code: String, modifier: Modifier = Modifier) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val background = MaterialTheme.colorScheme.surfaceContainerHighest.toArgb()
    var heightPx by remember(code) { mutableIntStateOf(0) }
    var state by remember(code) { mutableStateOf<String?>("loading") } // "loading", null = drawn, else the error
    var showCode by remember { mutableStateOf(false) }
    var fullScreen by remember { mutableStateOf(false) }
    val page = remember(code, dark, background) { mermaidPage(code, dark, background, report = true) }

    val failed = state?.takeIf { it != "loading" }
    if (failed != null) {
        // Couldn't draw it (bad diagram or no internet): show the code and why.
        Column(modifier) {
            Text(
                "Couldn't draw the diagram: $failed",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            CodeBlock("mermaid", code)
            TextButton(onClick = { state = "loading" }) { Text("Try again") }
        }
        return
    }
    if (showCode) {
        Column(modifier) {
            CodeBlock("mermaid", code)
            TextButton(onClick = { showCode = false }) { Text("Show diagram") }
        }
        return
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("diagram", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { showCode = true }) { Text("Code", style = MaterialTheme.typography.labelMedium) }
                TextButton(onClick = { fullScreen = true }, enabled = state == null) {
                    Text("Full screen", style = MaterialTheme.typography.labelMedium)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Box(contentAlignment = Alignment.Center) {
                // The page reports CSS pixels, which match dp.
                val shown = heightPx.dp
                AndroidView(
                    factory = { ctx ->
                        sandboxedWebView(ctx).apply {
                            setBackgroundColor(background)
                            isVerticalScrollBarEnabled = false
                            addJavascriptInterface(
                                MermaidBridge(
                                    onHeight = { h -> if (h > 0) heightPx = h },
                                    onDone = { ok, message -> state = if (ok) null else message.ifBlank { "unknown error" } },
                                ),
                                "Android",
                            )
                        }
                    },
                    update = { view ->
                        if (view.tag != page) {
                            view.tag = page
                            view.loadDataWithBaseURL("https://diagram.invalid/", page, "text/html", "utf-8", null)
                        }
                    },
                    onRelease = { it.destroy() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (heightPx > 0) shown.coerceAtMost(640.dp) else 120.dp),
                )
                if (state == "loading") CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        }
    }

    if (fullScreen) MermaidFullScreen(code, dark, background, onDismiss = { fullScreen = false })
}

/** The diagram on its own, pinch to zoom. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MermaidFullScreen(code: String, dark: Boolean, background: Int, onDismiss: () -> Unit) {
    val page = remember(code) { mermaidPage(code, dark, background, report = false) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Diagram") },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "Close") }
                    },
                )
            },
        ) { padding ->
            AndroidView(
                factory = { ctx ->
                    sandboxedWebView(ctx).apply {
                        setBackgroundColor(background)
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        loadDataWithBaseURL("https://diagram.invalid/", page, "text/html", "utf-8", null)
                    }
                },
                onRelease = { it.destroy() },
                modifier = Modifier.fillMaxSize().padding(padding),
            )
        }
    }
}
