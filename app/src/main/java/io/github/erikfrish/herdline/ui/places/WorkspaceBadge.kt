package io.github.erikfrish.herdline.ui.places

import android.graphics.BitmapFactory
import android.util.Base64
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

private val BadgeShape = RoundedCornerShape(6.dp)

/**
 * 20×20 dp workspace/project tile: renders an inline `data:image/` icon (SVG or raster) when the
 * server supplies one, otherwise falls back to a rounded initial tile tinted by [tint].
 */
@Composable
internal fun WorkspaceBadge(label: String, icon: String?, tint: Color?, modifier: Modifier = Modifier) {
    val decoded = remember(icon) { decodeWorkspaceIcon(icon) }
    val bg = tint?.copy(alpha = 0.22f) ?: MaterialTheme.colorScheme.surfaceContainerHighest
    val border = tint?.copy(alpha = 0.6f) ?: MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    val fg = tint ?: MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        modifier = modifier
            .size(20.dp)
            .clip(BadgeShape)
            .background(bg)
            .border(0.75.dp, border, BadgeShape)
            .testTag("workspace:badge"),
        contentAlignment = Alignment.Center,
    ) {
        when (decoded) {
            is WorkspaceIconData.Raster -> Image(
                bitmap = decoded.bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(20.dp),
            )
            is WorkspaceIconData.Svg -> {
                val html = remember(decoded.markup) { svgBadgeHtml(decoded.markup) }
                AndroidView(
                    factory = { context ->
                        WebView(context).apply {
                            settings.javaScriptEnabled = false
                            settings.blockNetworkLoads = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            setBackgroundColor(android.graphics.Color.TRANSPARENT)
                            isVerticalScrollBarEnabled = false
                            isHorizontalScrollBarEnabled = false
                            isClickable = false
                            isFocusable = false
                            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                            }
                            loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
                        }
                    },
                    update = { view ->
                        if (view.tag != html) {
                            view.tag = html
                            view.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
                        }
                    },
                    onRelease = { it.destroy() },
                    modifier = Modifier.size(16.dp),
                )
            }
            // Sized in dp like its tile: a letter that grew with the font scale would be cut by it.
            null -> with(LocalDensity.current) {
                Text(
                    text = workspaceInitial(label),
                    color = fg,
                    fontSize = 11.dp.toSp(),
                    lineHeight = 16.dp.toSp(),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}

internal sealed interface WorkspaceIconData {
    data class Raster(val bitmap: android.graphics.Bitmap) : WorkspaceIconData
    data class Svg(val markup: String) : WorkspaceIconData
}

internal fun decodeWorkspaceIcon(raw: String?): WorkspaceIconData? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (!trimmed.lowercase().startsWith("data:image/")) return null
    val comma = trimmed.indexOf(',')
    if (comma < 0) return null
    val header = trimmed.substring(0, comma).lowercase()
    val body = trimmed.substring(comma + 1)
    val bytes = if (header.contains(";base64")) {
        runCatching { Base64.decode(body, Base64.DEFAULT) }.getOrNull() ?: return null
    } else {
        runCatching { java.net.URLDecoder.decode(body, "UTF-8").toByteArray(Charsets.UTF_8) }.getOrNull()
            ?: body.toByteArray(Charsets.UTF_8)
    }
    if (bytes.isEmpty() || bytes.size > 64 * 1024) return null
    if (header.contains("svg")) {
        val markup = String(bytes, Charsets.UTF_8).trim()
        if (!markup.contains("<svg", ignoreCase = true) || markup.contains("<script", ignoreCase = true)) return null
        return WorkspaceIconData.Svg(markup)
    }
    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
    return WorkspaceIconData.Raster(bmp)
}

internal fun workspaceInitial(label: String): String {
    val trimmed = label.trim()
    if (trimmed.isEmpty()) return "?"
    val base = trimmed.substringAfterLast('/').substringAfterLast('\\').ifEmpty { trimmed }
    val lower = base.lowercase()
    val stripped = listOf("opencode-", "opencode_", "opencode ", "anomaly-", "anomaly_", "anomaly ")
        .firstOrNull { lower.startsWith(it) && base.length > it.length }
        ?.let { base.substring(it.length).trim() }
        ?: base
    val ch = stripped.firstOrNull { it.isLetterOrDigit() } ?: stripped.firstOrNull() ?: '?'
    return ch.uppercaseChar().toString()
}

private fun svgBadgeHtml(markup: String): String =
    "<!doctype html><html><head><meta charset=\"utf-8\"><style>" +
        "html,body{margin:0;padding:0;width:100%;height:100%;background:transparent;overflow:hidden;display:flex;align-items:center;justify-content:center;}" +
        "svg{width:100%;height:100%;display:block;}" +
        "</style></head><body>$markup</body></html>"
