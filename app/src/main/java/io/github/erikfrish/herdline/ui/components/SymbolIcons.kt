package io.github.erikfrish.herdline.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/*
 * Material Symbols chat_bubble, terminal, palette, vpn_key and content_copy.
 * The path data is copied from material-icons-extended (Icons.Filled.ChatBubble,
 * Icons.Filled.Terminal, Icons.Filled.Palette, Icons.Filled.VpnKey,
 * Icons.Filled.ContentCopy, Copyright The Android Open Source Project,
 * Apache-2.0), so the app keeps only the core icons
 * dependency.
 */

/** A speech bubble: the Chat mode, where the header is too tight for the word. */
val ChatIcon: ImageVector by lazy {
    symbol("ChatBubble", "M20,2H4c-1.1,0 -2,0.9 -2,2v18l4,-4h14c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2z")
}

/** A terminal window with a prompt: the Terminal mode and its settings. */
val TerminalIcon: ImageVector by lazy {
    symbol(
        "Terminal",
        "M20,4H4C2.89,4 2,4.9 2,6v12c0,1.1 0.89,2 2,2h16c1.1,0 2,-0.9 2,-2V6C22,4.9 21.11,4 20,4z" +
            "M20,18H4V8h16V18zM18,17h-6v-2h6V17zM7.5,17l-1.41,-1.41L8.67,13l-2.59,-2.59L7.5,9l4,4L7.5,17z",
    )
}

/** A painter's palette: Appearance. */
val PaletteIcon: ImageVector by lazy {
    symbol(
        "Palette",
        "M12,3c-4.97,0 -9,4.03 -9,9s4.03,9 9,9c0.83,0 1.5,-0.67 1.5,-1.5c0,-0.39 -0.15,-0.74 -0.39,-1.01" +
            "c-0.23,-0.26 -0.38,-0.61 -0.38,-0.99c0,-0.83 0.67,-1.5 1.5,-1.5H16c2.76,0 5,-2.24 5,-5c0,-4.42 -4.03,-8 -9,-8z" +
            "M6.5,12c-0.83,0 -1.5,-0.67 -1.5,-1.5S5.67,9 6.5,9S8,9.67 8,10.5S7.33,12 6.5,12z" +
            "M9.5,8C8.67,8 8,7.33 8,6.5S8.67,5 9.5,5s1.5,0.67 1.5,1.5S10.33,8 9.5,8z" +
            "M14.5,8c-0.83,0 -1.5,-0.67 -1.5,-1.5S13.67,5 14.5,5s1.5,0.67 1.5,1.5S15.33,8 14.5,8z" +
            "M17.5,12c-0.83,0 -1.5,-0.67 -1.5,-1.5S16.67,9 17.5,9s1.5,0.67 1.5,1.5S18.33,12 17.5,12z",
    )
}

/** A key: SSH keys and certificates. */
val KeyIcon: ImageVector by lazy {
    symbol(
        "VpnKey",
        "M12.65,10C11.83,7.67 9.61,6 7,6c-3.31,0 -6,2.69 -6,6s2.69,6 6,6c2.61,0 4.83,-1.67 5.65,-4H17v4h4v-4h2v-4H12.65z" +
            "M7,14c-1.1,0 -2,-0.9 -2,-2s0.9,-2 2,-2s2,0.9 2,2S8.1,14 7,14z",
    )
}

/** Two stacked sheets: Duplicate. */
val CopyIcon: ImageVector by lazy {
    symbol(
        "ContentCopy",
        "M16,1H4c-1.1,0 -2,0.9 -2,2v14h2V3h12V1z" +
            "M19,5H8c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h11c1.1,0 2,-0.9 2,-2V7c0,-1.1 -0.9,-2 -2,-2zM19,21H8V7h11v14z",
    )
}

/** Two closing quote marks: Quote a message (Icons.Filled.FormatQuote, Apache-2.0). */
val QuoteIcon: ImageVector by lazy {
    symbol("FormatQuote", "M6,17h3l2,-4V7H5v6h3zM14,17h3l2,-4V7h-6v6h3z")
}

/** A window cut into a left and a right pane: Split right. Drawn here, not copied. */
val SplitRightIcon: ImageVector by lazy {
    symbol("SplitRight", "M3,4h18v16H3z M5,6v12h6V6z M13,6v12h6V6z", PathFillType.EvenOdd)
}

/** A window cut into a top and a bottom pane: Split down. Drawn here, not copied. */
val SplitDownIcon: ImageVector by lazy {
    symbol("SplitDown", "M3,4h18v16H3z M5,6v5h14V6z M5,13v5h14v-5z", PathFillType.EvenOdd)
}

/** Four corners pointing out: Zoom (Icons.Filled.Fullscreen, Apache-2.0). */
val ZoomIcon: ImageVector by lazy {
    symbol("Zoom", "M7,14H5v5h5v-2H7v-3zM5,10h2V7h3V5H5v5zM17,17h-3v2h5v-5h-2v3zM14,5v2h3v3h2V5h-5z")
}

/** A paperclip: Attachments (Icons.Filled.AttachFile, Apache-2.0). */
val AttachIcon: ImageVector by lazy {
    symbol("AttachFile", "M16.5,6v11.5c0,2.21 -1.79,4 -4,4s-4,-1.79 -4,-4V5c0,-1.38 1.12,-2.5 2.5,-2.5s2.5,1.12 2.5,2.5v10.5c0,0.55 -0.45,1 -1,1s-1,-0.45 -1,-1V6H10v9.5c0,1.38 1.12,2.5 2.5,2.5s2.5,-1.12 2.5,-2.5V5c0,-2.21 -1.79,-4 -4,-4S7,2.79 7,5v12.5c0,3.04 2.46,5.5 5.5,5.5s5.5,-2.46 5.5,-5.5V6h-1.5z")
}

private fun symbol(name: String, path: String, fill: PathFillType = PathFillType.NonZero): ImageVector =
    ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(pathData = addPathNodes(path), pathFillType = fill, fill = SolidColor(Color.Black))
        .build()
