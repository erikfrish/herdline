package io.github.erikfrish.herdline.service

import io.github.erikfrish.herdline.core.ShellView

/** What one attached node contributes to the agent counts. */
data class NodeSnapshot(
    val connected: Boolean,
    val view: ShellView?,
)

/** What the Settings preview shows of the foreground card: its Attached content, at [level]. */
internal data class NotificationCardPreview(val nodes: Int, val host: String?, val agents: Int, val needYou: Int, val level: io.github.erikfrish.herdline.data.LockDetail, val connection: AttachedState)
