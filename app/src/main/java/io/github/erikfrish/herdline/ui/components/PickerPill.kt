package io.github.erikfrish.herdline.ui.components

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * The one trigger of a scope, filter or view choice (P4): an outlined 40 dp pill
 * in a 48 dp touch target, the current choice and a chevron. What it opens (a
 * menu or a sheet) is the caller's. A [dot] (tagged [dotTag]) marks a choice that leaves things out.
 * [modifier] carries the test tag and the caller's own semantics; the label's
 * words are left to those, so give it a description when it should differ.
 * The colours default to the app scheme; chat surfaces pass their own.
 */
@Composable
fun PickerPill(
    label: String,
    modifier: Modifier = Modifier,
    dot: Boolean = false,
    dotTag: String = "picker:dot",
    border: Color = MaterialTheme.colorScheme.outlineVariant,
    ink: Color = MaterialTheme.colorScheme.onSurface,
    chevron: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    dotColor: Color = MaterialTheme.colorScheme.primary,
    onClickLabel: String? = null,
    onClick: () -> Unit,
) {
    val press = remember { MutableInteractionSource() }
    Row(
        modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 40.dp)
            .pressScale(press, 0.94f)
            .clip(CircleShape)
            .border(1.dp, border, CircleShape)
            .clickable(interactionSource = press, indication = LocalIndication.current, role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
            .padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (dot) Box(Modifier.size(8.dp).background(dotColor, CircleShape).testTag(dotTag))
        Text(
            label, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 160.dp).clearAndSetSemantics { },
        )
        Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(18.dp), tint = chevron)
    }
}
