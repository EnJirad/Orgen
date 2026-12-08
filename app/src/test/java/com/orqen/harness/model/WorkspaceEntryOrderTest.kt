package com.orqen.harness.model

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceEntryOrderTest {

    private fun dir(path: String, modifiedAtMillis: Long = 0L): WorkspaceEntry = WorkspaceEntry(
        path = path,
        name = path.substringAfterLast('/'),
        isDirectory = true,
        depth = path.count { it == '/' },
        modifiedAtMillis = modifiedAtMillis,
    )

    private fun file(path: String, modifiedAtMillis: Long = 0L): WorkspaceEntry = WorkspaceEntry(
        path = path,
        name = path.substringAfterLast('/'),
        isDirectory = false,
        depth = path.count { it == '/' },
        modifiedAtMillis = modifiedAtMillis,
    )

    @Test
    fun `folders always precede files and both sort alphabetically ignoring recency`() {
        val entries = listOf(
            file("zeta.kt", modifiedAtMillis = 9_999_999L),
            file("alpha.kt", modifiedAtMillis = 100L),
            dir("src", modifiedAtMillis = 50L),
            dir("App", modifiedAtMillis = 10L),
            file("Beta.kt", modifiedAtMillis = 5_000_000L),
        )

        val sorted = WorkspaceEntryOrder.sortTree(entries)

        assertEquals(
            listOf("App", "src", "alpha.kt", "Beta.kt", "zeta.kt"),
            sorted.map { it.path },
        )
    }

    @Test
    fun `nested directory tree keeps parent before sorted descendants`() {
        val entries = listOf(
            file("README.md", modifiedAtMillis = 500_000L),
            file("src/z.kt", modifiedAtMillis = 999_999L),
            file("src/a.kt", modifiedAtMillis = 1L),
            dir("src/ui", modifiedAtMillis = 2L),
            file("src/ui/Screen.kt", modifiedAtMillis = 3L),
            dir("src", modifiedAtMillis = 4L),
            dir("docs", modifiedAtMillis = 5L),
        )

        val sorted = WorkspaceEntryOrder.sortTree(entries)

        assertEquals(
            listOf(
                "docs",
                "src",
                "src/ui",
                "src/ui/Screen.kt",
                "src/a.kt",
                "src/z.kt",
                "README.md",
            ),
            sorted.map { it.path },
        )
    }
}
