package io.github.erikfrish.herdline.ui.chat.tsp

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExitToApp
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.ui.components.ChatIcon
import io.github.erikfrish.herdline.ui.components.CopyIcon
import io.github.erikfrish.herdline.ui.components.KeyIcon
import io.github.erikfrish.herdline.ui.components.TerminalIcon

// Material shapes (Apache-2.0, as in SymbolIcons.kt) for the few omp icons the core set lacks.
private fun symbol(name: String, path: String): ImageVector =
    ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(addPathNodes(path), fill = SolidColor(Color.Black), pathFillType = PathFillType.NonZero)
        .build()

private val Bolt by lazy { symbol("Bolt", "M7,2v11h3v9l7,-12h-4l4,-8z") }
private val Bulb by lazy {
    symbol(
        "Lightbulb",
        "M9,21c0,0.55 0.45,1 1,1h4c0.55,0 1,-0.45 1,-1v-1H9v1zM12,2C8.14,2 5,5.14 5,9c0,2.38 1.19,4.47 3,5.74V17c0,0.55 0.45,1 1,1h6c0.55,0 1,-0.45 1,-1v-2.26c1.81,-1.27 3,-3.36 3,-5.74 0,-3.86 -3.14,-7 -7,-7z",
    )
}
private val Folder by lazy { symbol("Folder", "M10,4H4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V8c0,-1.1 -0.9,-2 -2,-2h-8l-2,-2z") }
private val File by lazy { symbol("File", "M6,2c-1.1,0 -1.99,0.9 -1.99,2L4,20c0,1.1 0.89,2 1.99,2H18c1.1,0 2,-0.9 2,-2V8l-6,-6H6zM13,9V3.5L18.5,9H13z") }

/** omp's icon names as Material icons; one the table doesn't know gets a neutral chevron, never a dot. */
fun tspIcon(name: String?): ImageVector = when (name) {
    "action", "fast", "rocket" -> Bolt
    "plus", "add", "folderPlus" -> Icons.Default.Add
    "history", "restart", "refresh", "redo", "loop", "rewind", "compress", "undo", "clock" -> Icons.Default.Refresh
    "model", "cpu", "swap", "tools", "hammer", "stethoscope", "extension", "mcp" -> Icons.Default.Build
    "settings", "gear", "keyboard", "rule" -> Icons.Default.Settings
    "rename", "edit", "pencil" -> Icons.Default.Edit
    "login", "signIn", "key" -> KeyIcon
    "lock" -> Icons.Default.Lock
    "signOut", "exit", "power" -> Icons.Default.ExitToApp
    "vibe", "wave", "vibrate", "voice", "bell" -> Icons.Default.Notifications
    "skill", "lightbulb", "sparkles", "brain", "advisor", "goal", "prewalk" -> Bulb
    "folder", "dir", "folderMinus", "folderMove" -> Folder
    "file", "clipboard", "export", "news", "package", "inbox", "prompt" -> File
    "trash", "eraser" -> Icons.Default.Delete
    "search", "compass" -> Icons.Default.Search
    "globe", "host", "computer", "browser", "pin" -> Icons.Default.Place
    "copy" -> CopyIcon
    "terminal", "shell", "bash" -> TerminalIcon
    "message", "chat", "session", "context", "handoff" -> ChatIcon
    "info", "question", "bug", "stats", "gauge" -> Icons.Default.Info
    "warning", "shield", "alert" -> Icons.Default.Warning
    "check" -> Icons.Default.Check
    "close", "x", "error" -> Icons.Default.Close
    "star" -> Icons.Default.Star
    "share", "broadcast" -> Icons.Default.Share
    "list", "todo", "plan", "jobs", "tree", "queue" -> Icons.Default.List
    "agents", "users", "user" -> Icons.Default.Person
    "play" -> Icons.Default.PlayArrow
    "cart" -> Icons.Default.ShoppingCart
    "time" -> Icons.Default.DateRange
    "send" -> Icons.Default.Send
    "memory" -> Icons.Default.Favorite
    "expand" -> Icons.Default.KeyboardArrowDown
    else -> Icons.Default.KeyboardArrowRight
}

@Composable
fun TspIconView(name: String?, tint: Color, size: Dp = 18.dp, modifier: Modifier = Modifier) {
    Icon(tspIcon(name), null, modifier.size(size), tint = tint)
}
