package io.github.erikfrish.herdline.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class StatusLineTest {
    @Test fun theStatusLineNamesTheFolderAPathEndsIn() {
        assertEquals("work", folderOf("/home/u/projects/work/"))
        assertEquals("~", folderOf("/home/u", home = "/home/u/"))
        assertEquals("/", folderOf("/"))
    }
}
