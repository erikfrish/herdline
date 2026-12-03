package io.github.erikfrish.herdline.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HostFilesTest {
    private val ok = """{"ok":true,"files":["a.kt","dir/b.kt",""],"truncated":false}"""

    @Test
    fun aListingIsItsNonEmptyNamesAndARefusalIsNone() {
        assertEquals(listOf("a.kt", "dir/b.kt"), HostFilesJson.parse(ok))
        assertNull(HostFilesJson.parse("""{"ok":false,"reason":"no_folder"}"""))
        assertNull(HostFilesJson.parse("""{"ok":true}"""))
        assertNull(HostFilesJson.parse("nope"))
        assertNull(HostFilesJson.parse(null))
    }

    @Test
    fun aFolderIsReadOnceUntilThirtySecondsPassAndAFailureIsNotKept() = runBlocking {
        var clock = 1_000L
        val asked = mutableListOf<String>()
        var reply: String? = null
        val files = HostFiles(read = { cwd -> asked += cwd; reply }, now = { clock })
        assertEquals(emptyList<String>(), files.list("/p"))
        reply = ok
        assertEquals(listOf("a.kt", "dir/b.kt"), files.list("/p"))
        reply = """{"ok":true,"files":["new"]}"""
        clock += 29_999
        assertEquals(listOf("a.kt", "dir/b.kt"), files.list("/p"))
        assertEquals(listOf("new"), files.list("/q"))
        clock += 1
        assertEquals(listOf("new"), files.list("/p"))
        assertEquals(listOf("/p", "/p", "/q", "/p"), asked)
    }
}
