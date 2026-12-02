package io.github.erikfrish.herdline.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.ui.chat.ChatType

/**
 * A tool's state at the end of its head row, drawn like a small outlined
 * M3 AssistChip but not a target of its own: the row is the target, and a
 * full chip's 48 dp would make every collapsed row taller. TalkBack hears
 * the state from the head's one node.
 */
@Composable
internal fun StatusChip(label: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, color),
        modifier = Modifier.clearAndSetSemantics {},
    ) {
        Text(label, style = ChatType.meta.copy(color = color), maxLines = 1, modifier = Modifier.padding(horizontal = 8.dp, vertical = 1.dp))
    }
}
