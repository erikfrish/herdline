package io.github.erikfrish.herdline.ui.session

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R

private const val PREFS = "herdline_hints"
private const val KEY = "gestures_hint_v1"

/** Whether the one-time gestures hint was dismissed: [seen] reads it, [markSeen] persists it. */
internal class GesturesHintGate(private val seen: () -> Boolean, private val markSeen: () -> Unit) {
    var due by mutableStateOf(!seen())
        private set

    /** Dismissed for good: it never shows again, not even after a restart. */
    fun dismiss() {
        markSeen()
        due = false
    }

    companion object {
        fun of(prefs: SharedPreferences) = GesturesHintGate(
            { prefs.getBoolean(KEY, false) },
            { prefs.edit().putBoolean(KEY, true).apply() },
        )
    }
}

/** The one-time explanation of the session screen's gestures; "Got it" is the only way out and it is final. */
@Composable
internal fun GesturesHint() {
    val context = LocalContext.current
    val gate = remember { GesturesHintGate.of(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)) }
    if (!gate.due) return
    AlertDialog(
        onDismissRequest = gate::dismiss,
        title = { Text(stringResource(R.string.gestures_hint_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                HintRow(Icons.AutoMirrored.Filled.ArrowForward, null, R.string.gestures_hint_sidebar)
                HintRow(Icons.AutoMirrored.Filled.ArrowBack, Icons.AutoMirrored.Filled.ArrowForward, R.string.gestures_hint_tabs)
                HintRow(Icons.Filled.KeyboardArrowDown, null, R.string.gestures_hint_sheets)
            }
        },
        confirmButton = { TextButton(onClick = gate::dismiss) { Text(stringResource(R.string.gestures_hint_ok)) } },
    )
}

@Composable
private fun HintRow(icon: ImageVector, second: ImageVector?, text: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
        if (second != null) Icon(second, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(16.dp))
        Text(stringResource(text), style = MaterialTheme.typography.bodyMedium)
    }
}
