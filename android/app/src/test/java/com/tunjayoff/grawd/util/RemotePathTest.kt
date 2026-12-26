package com.tunjayoff.grawd.util

import com.tunjayoff.grawd.ui.components.FILE_PATH_REGEX
import org.junit.Assert.assertEquals
import org.junit.Test

class RemotePathTest {
    @Test
    fun `last segment on Linux and Windows`() {
        assertEquals("app", "/home/me/app/".pathName())
        assertEquals("app", "C:\\Users\\me\\app\\".pathName())
        assertEquals("app", "C:/Users/me/app".pathName())
        assertEquals("main.kt", "src/main.kt".pathName())
        assertEquals("a\\b", "/home/me/a\\b".pathName()) // A backslash is a legal character on Linux
        assertEquals("", "".pathName())
    }

    @Test
    fun `Linux breadcrumbs`() {
        assertEquals(
            listOf("~" to "/home/me", "code" to "/home/me/code", "app" to "/home/me/code/app"),
            buildPathBreadcrumbs("/home/me/code/app/", "/home/me"),
        )
        assertEquals(listOf("srv" to "/srv", "www" to "/srv/www"), buildPathBreadcrumbs("/srv/www", "/home/me"))
        assertEquals(listOf("home" to "/home", "me2" to "/home/me2"), buildPathBreadcrumbs("/home/me2", "/home/me"))
        assertEquals(listOf("~" to "/home/me"), buildPathBreadcrumbs("", "/home/me"))
    }

    @Test
    fun `Windows breadcrumbs`() {
        val home = "C:\\Users\\me"
        assertEquals(listOf("~" to home), buildPathBreadcrumbs(home, home))
        assertEquals(
            listOf("~" to home, "code" to "$home\\code", "app" to "$home\\code\\app"),
            buildPathBreadcrumbs("$home\\code\\app", home),
        )
        assertEquals(listOf("D:" to "D:", "work" to "D:\\work"), buildPathBreadcrumbs("D:\\work", home))
    }

    @Test
    fun `paths within the folder of a session`() {
        assertEquals("src/a.kt", "/w/app/src/a.kt".relativeTo("/w/app"))
        assertEquals("src/a.kt", "/w/app/src/a.kt".relativeTo("/w/app/"))
        assertEquals("src\\a.kt", "c:\\W\\src\\a.kt".relativeTo("C:\\w"))
        for ((path, folder) in listOf("/w/application/a" to "/w/app", "/w/app" to "/w/app", "/x/a" to "", "/x/a" to "/")) {
            assertEquals(path, path.relativeTo(folder))
        }
    }

    @Test
    fun `file links in chat text`() {
        fun links(text: String) = FILE_PATH_REGEX.findAll(text).map { it.value }.toList()
        assertEquals(listOf("/home/me/a.md", "~/src/b.kt#L10-L20"), links("see /home/me/a.md and ~/src/b.kt#L10-L20."))
        assertEquals(listOf("C:\\Users\\me\\a.md"), links("see C:\\Users\\me\\a.md."))
        assertEquals(listOf("C:/Users/me/a.md"), links("see C:/Users/me/a.md or src\\b.kt"))
        assertEquals(listOf("file:///C:/Users/me/a.md"), links("[a](file:///C:/Users/me/a.md)"))
        // Relative paths and bare file names are not real links
        assertEquals(emptyList<String>(), links("see shell/sidebar.rs, state/update/sidebar.rs, src/b.kt#L10-L20 and sidebar.rs"))
    }
}
