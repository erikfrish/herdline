package io.github.erikfrish.herdline.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.erikfrish.herdline.R

/** Colours of an [AgentChoiceRow]. */
class ChoiceColors(val accent: Color, val text: Color, val muted: Color, val dim: Color)

/**
 * One option of a single or multiple choice. Single ones are radio rows (`selectable`, RadioButton role) and
 * belong in a `Modifier.selectableGroup()` container; multiple ones are `toggleable` checkboxes. The whole row
 * is the touch target and the one semantics node; the control itself only draws.
 */
@Composable
fun AgentChoiceRow(
    label: AnnotatedString,
    detail: AnnotatedString?,
    selected: Boolean,
    multi: Boolean,
    enabled: Boolean,
    recommended: Boolean,
    colors: ChoiceColors,
    modifier: Modifier = Modifier,
    dimmed: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val tint = if (selected) colors.accent.copy(alpha = 0.12f) else Color.Transparent
    val base = modifier.fillMaxWidth().clip(shape).background(tint).let {
        if (multi) it.toggleable(selected, enabled = enabled, role = Role.Checkbox) { onClick() }
        else it.selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
    }
    Row(
        base.padding(horizontal = 12.dp, vertical = 4.dp).heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (multi) Checkbox(selected, onCheckedChange = null, enabled = enabled, colors = CheckboxDefaults.colors(checkedColor = colors.accent, uncheckedColor = colors.muted))
        else RadioButton(selected, onClick = null, enabled = enabled, colors = RadioButtonDefaults.colors(selectedColor = colors.accent, unselectedColor = colors.muted))
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label, color = if (dimmed) colors.dim else colors.text,
                    style = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f, fill = false),
                )
                if (recommended) {
                    Text(
                        stringResource(R.string.ask_recommended),
                        Modifier.border(1.dp, colors.accent, RoundedCornerShape(9.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
                        color = colors.accent, fontSize = 10.5.sp, lineHeight = 14.sp, maxLines = 1,
                    )
                }
            }
            detail?.takeIf { it.isNotEmpty() }?.let { Text(it, color = colors.muted, style = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp)) }
        }
        trailing?.invoke()
    }
}
