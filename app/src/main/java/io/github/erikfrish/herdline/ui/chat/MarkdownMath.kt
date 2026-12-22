package io.github.erikfrish.herdline.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag

private val TEX_SYMBOLS = mapOf("alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "theta" to "θ", "lambda" to "λ", "mu" to "μ", "pi" to "π", "sigma" to "σ", "sum" to "∑", "int" to "∫", "infty" to "∞", "le" to "≤", "ge" to "≥", "neq" to "≠", "approx" to "≈", "times" to "×", "cdot" to "·", "to" to "→", "Rightarrow" to "⇒")
private val SUPER = "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁽⁾ⁿᵢ"

internal fun mathSpanStyle() = SpanStyle(fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic)

internal fun formatTex(tex: String, display: Boolean): String {
    var s = tex.replace(Regex("\\\\text\\s*\\{([^}]*)}"), "$1").replace(Regex("\\\\mathrm\\s*\\{([^}]*)}"), "$1")
    s = s.replace(Regex("\\\\frac\\s*\\{([^{}]*)}\\s*\\{([^{}]*)}")) { if (display) "${it.groupValues[1]}\n────\n${it.groupValues[2]}" else "(${it.groupValues[1]})/(${it.groupValues[2]})" }
    s = s.replace(Regex("\\\\sqrt\\s*\\{([^{}]*)}"), "√($1)")
    TEX_SYMBOLS.forEach { (name, symbol) -> s = s.replace("\\\\$name", symbol) }
    s = s.replace(Regex("\\^\\{([^{}]*)}")) { it.groupValues[1].map { c -> SUPER.getOrNull(c.digitToIntOrNull() ?: -1) ?: c }.joinToString("") }
    s = s.replace(Regex("_\\{([^{}]*)}"), "_$1")
    return s.replace(Regex("\\^([0-9A-Za-z])")) { it.groupValues[1].map { c -> SUPER.getOrNull(c.digitToIntOrNull() ?: -1) ?: c }.joinToString("") }
        .replace("\\\\", "")
}

@Composable
internal fun MathBlock(tex: String, colors: ChatColors, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { kotlinx.coroutines.delay(1200); copied = false } }
    Column(modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(colors.codeBg).border(1.dp, colors.rule, MaterialTheme.shapes.medium).testTag("chat:math").padding(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("math", "\$\$$tex\$\$")); copied = true }) { Text(if (copied) "Copied" else "Copy") }
        }
        Text(formatTex(tex, true), style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Serif), color = colors.text, modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp))
    }
}
