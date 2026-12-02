package io.github.erikfrish.herdline.data

/** What the Attached card can show beyond its title; unavailable values are never invented. */
enum class NotificationField(val id: String) { Host("host"), Counts("counts") }

object NotificationFields {
    val DEFAULT = listOf("counts")
    val ALL = NotificationField.entries.map { it.id }

    /** Both fields name more than the connection state, so only Full detail permits them. */
    fun allowed(detail: LockDetail): Boolean = detail == LockDetail.Full

    /** Saved ids from older versions that named fields since removed are dropped. */
    fun normalized(ids: List<String>): List<String> = ids.filter { it in ALL }.distinct()
    fun toggle(ids: List<String>, id: String): List<String> =
        if (id in ids) ids.filterNot { it == id } else normalized(ids + id)
}
