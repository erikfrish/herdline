package io.github.erikfrish.herdline.ui.chat

import android.graphics.Color
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.FormField
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

/*
 * The controls a form needs beyond plain text and choices: a date or time picked on a calendar or clock
 * face, an inline SVG drawn as a picture, and a Mermaid diagram as its source with a way to see it drawn.
 */

/** The `<input type>`s answered with a picker: their value stays the text HTML submits (`2026-12-24`, `09:30`). */
internal fun pickerType(field: FormField.Text): String? = field.type.takeIf { it == "date" || it == "time" || it == "datetime-local" }

/** [text]'s day as the date picker's UTC midnight, or null when it is no ISO date. */
internal fun dateMillis(text: String): Long? =
    runCatching { LocalDate.parse(text.trim().take(10)).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()

/** The ISO date of the date picker's [millis] (a UTC midnight). */
internal fun isoDate(millis: Long): String = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate().toString()

/** [text]'s time of day (`09:30`, or the time of a `2026-12-24T09:30`), or null when it has none. */
internal fun timeOf(text: String): LocalTime? = runCatching { LocalTime.parse(text.trim().substringAfter('T')) }.getOrNull()

/** The value a `datetime-local` input submits for [date] and [hour]:[minute]. */
internal fun dateTimeValue(date: String, hour: Int, minute: Int): String = "${date}T${"%02d:%02d".format(hour, minute)}"

/**
 * The trailing action of a date or time field: a calendar, then (for `datetime-local`) a clock, whose
 * choice becomes the field's text. The text stays editable by keyboard too.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PickerAction(field: FormField.Text, text: String, enabled: Boolean, onText: (String) -> Unit) {
    val type = pickerType(field) ?: return
    // Which face is open: none, the calendar, or the clock (with the day the calendar gave, for datetime-local).
    var stage by rememberSaveable(field.name) { mutableStateOf("") }
    var day by rememberSaveable(field.name) { mutableStateOf("") }
    val ok = stringResource(R.string.form_pick_ok)
    val cancel = stringResource(R.string.form_pick_cancel)
    IconButton({ stage = if (type == "time") "time" else "date" }, Modifier.testTag("chat:form:pick:${field.name}"), enabled = enabled) {
        Icon(Icons.Filled.DateRange, stringResource(if (type == "time") R.string.form_pick_time else R.string.form_pick_date))
    }
    if (stage == "date") {
        val state = rememberDatePickerState(initialSelectedDateMillis = dateMillis(text))
        DatePickerDialog(
            onDismissRequest = { stage = "" },
            confirmButton = {
                TextButton({
                    val picked = state.selectedDateMillis?.let(::isoDate)
                    if (picked != null && type == "datetime-local") {
                        day = picked
                        stage = "time"
                    } else {
                        picked?.let(onText)
                        stage = ""
                    }
                }, Modifier.testTag("chat:form:pick:ok")) { Text(ok) }
            },
            dismissButton = { TextButton({ stage = "" }) { Text(cancel) } },
        ) { DatePicker(state) }
    }
    if (stage == "time") {
        val now = timeOf(text)
        val state = rememberTimePickerState(initialHour = now?.hour ?: 9, initialMinute = now?.minute ?: 0, is24Hour = true)
        AlertDialog(
            onDismissRequest = { stage = "" },
            title = { Text(stringResource(R.string.form_pick_time)) },
            text = { TimePicker(state) },
            confirmButton = {
                TextButton({
                    onText(if (type == "datetime-local") dateTimeValue(day, state.hour, state.minute) else "%02d:%02d".format(state.hour, state.minute))
                    stage = ""
                }, Modifier.testTag("chat:form:pick:ok")) { Text(ok) }
            },
            dismissButton = { TextButton({ stage = "" }) { Text(cancel) } },
        )
    }
}

/** [markup]'s height over its width, from its `viewBox` or else its `width`/`height`; null when it gives neither. */
internal fun svgAspect(markup: String): Float? {
    val open = markup.substringBefore('>')
    fun attr(name: String) = Regex("""\s$name\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(open)?.groupValues?.get(1)
    attr("viewBox")?.trim()?.split(Regex("[\\s,]+"))?.mapNotNull(String::toFloatOrNull)?.takeIf { it.size == 4 && it[2] > 0 && it[3] > 0 }?.let { return it[3] / it[2] }
    val width = attr("width")?.removeSuffix("px")?.toFloatOrNull()
    val height = attr("height")?.removeSuffix("px")?.toFloatOrNull()
    return if (width != null && height != null && width > 0 && height > 0) height / width else null
}

/**
 * The page an SVG is drawn in: nothing it names is fetched (the policy allows inline styles and `data:`
 * pictures only), no script runs, and the picture fills the width it is given.
 */
internal fun svgPage(markup: String, cssVars: String = ""): String =
    "<!doctype html><html><head><meta charset=\"utf-8\">" +
        "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data:; style-src 'unsafe-inline'\">" +
        "<style>html,body{margin:0;padding:0;background:transparent;overflow:hidden}svg{display:block;width:100%;height:100%}$cssVars</style>" +
        "</head><body>$markup</body></html>"

private fun androidx.compose.ui.graphics.Color.hex(): String =
    "#%06X".format(this.toArgb() and 0xFFFFFF)

/** `:root` rules that give an SVG the active chat theme: `currentColor`, `--fg`, `--accent`, `--c1`..`--c6` and the rest. */
internal fun svgThemeVars(colors: ChatColors): String {
    val dark = colors.bg.luminance() < 0.5f
    val v = linkedMapOf(
        "fg" to colors.text, "muted" to colors.muted, "border" to colors.border, "surface" to colors.surf,
        "accent" to colors.accent, "success" to colors.done, "warning" to colors.blocked, "error" to colors.err,
        "c1" to colors.accent, "c2" to colors.done, "c3" to colors.working,
        "c4" to colors.blocked, "c5" to colors.err, "c6" to colors.muted,
    )
    return ":root{color-scheme:${if (dark) "dark" else "light"};color:var(--fg);" +
        v.entries.joinToString("") { "--${it.key}:${it.value.hex()};" } + "}"
}

/** The markup of a `data:image/svg+xml` picture (base64 or percent-encoded), or null when it is none. */
internal fun svgDataMarkup(src: String): String? {
    val comma = src.indexOf(',')
    if (comma < 0 || !src.startsWith("data:", ignoreCase = true)) return null
    val meta = src.substring(5, comma).lowercase().split(';').map(String::trim)
    if (meta.first() != "image/svg+xml") return null
    val payload = src.substring(comma + 1)
    return runCatching {
        if ("base64" in meta) String(java.util.Base64.getMimeDecoder().decode(payload), Charsets.UTF_8)
        else java.net.URLDecoder.decode(payload.replace("+", "%2B"), "UTF-8")
    }.getOrNull()?.takeIf { it.contains("<svg", ignoreCase = true) }
}

/** An SVG drawn by the system's WebView with scripts and every load off, as tall as its own proportions say. */
@Composable
internal fun SvgPicture(markup: String, description: String, modifier: Modifier = Modifier, cssVars: String = "") {
    // Height over width, kept between a strip and a tall portrait so one picture never fills the screen.
    val aspect = remember(markup) { (svgAspect(markup) ?: 0.75f).coerceIn(0.15f, 1.5f) }
    val page = remember(markup, cssVars) { svgPage(markup, cssVars) }
    AndroidView(
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = false
                settings.blockNetworkLoads = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                setBackgroundColor(Color.TRANSPARENT)
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                contentDescription = description
                // A link in the picture goes nowhere.
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                }
                loadDataWithBaseURL(null, page, "text/html", "utf-8", null)
            }
        },
        onRelease = { it.destroy() },
        modifier = modifier.fillMaxWidth().aspectRatio(1f / aspect).testTag("chat:form:svg-picture"),
    )
}

/**
 * The link that draws [source] on mermaid.live: the diagram is in the link's fragment, which the browser
 * keeps to itself, so it never reaches a server.
 */
internal fun mermaidViewUrl(source: String): String {
    val state = JSONObject().put("code", source).put("mermaid", "{\"theme\":\"default\"}").put("autoSync", true).put("updateDiagram", true)
    return "https://mermaid.live/view#base64:" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(state.toString().toByteArray(Charsets.UTF_8))
}

/** A Mermaid diagram: Herdline draws no Mermaid, so its source in monospace, and View draws it in the browser. */
@Composable
internal fun FormMermaid(source: String, colors: ChatColors) {
    val uri = LocalUriHandler.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("chat:form:mermaid")) {
        CodeBlock(source, colors, stringResource(R.string.form_diagram))
        Text(
            stringResource(R.string.form_diagram_view),
            style = ChatType.action.copy(color = colors.accentText),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) { uri.openUri(mermaidViewUrl(source)) }
                .padding(vertical = 14.dp)
                .testTag("chat:form:mermaid:view"),
        )
    }
}
