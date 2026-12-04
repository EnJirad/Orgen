package com.enjirad.orqen.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkReportBuilderTest {
    private fun change(
        path: String,
        additions: Int = 1,
        deletions: Int = 0,
        status: ChangeStatus = ChangeStatus.MODIFIED,
        accepted: Boolean? = null,
    ) = ChangeItem(
        path = path,
        additions = additions,
        deletions = deletions,
        status = status,
        accepted = accepted,
    )

    @Test
    fun groupsFilesIntoThePartOfTheProjectTheyBelongTo() {
        val report = WorkReportBuilder.build(
            changes = listOf(
                change("app/src/main/java/com/enjirad/orqen/ui/OrqenApp.kt", additions = 40, deletions = 5),
                change("app/src/main/java/com/enjirad/orqen/data/AppPreferences.kt", additions = 10),
                change("app/src/test/java/com/enjirad/orqen/model/WorkReportBuilderTest.kt", status = ChangeStatus.ADDED, additions = 60),
                change("docs/branding/BRANDING_GUIDE.md", additions = 3),
                change("app/build.gradle.kts", additions = 1),
                change("app/src/main/res/values/strings_report.xml", status = ChangeStatus.ADDED, additions = 22),
                change("app/src/main/cpp/orqen_launcher.c", additions = 4),
                change("orqen-update.json", additions = 1, deletions = 1),
                change("debug.apk", status = ChangeStatus.DELETED, deletions = 0),
            ),
        )

        assertEquals(
            listOf(
                WorkArea.INTERFACE,
                WorkArea.CODE,
                WorkArea.TESTS,
                WorkArea.DOCS,
                WorkArea.BUILD,
                WorkArea.RESOURCES,
                WorkArea.NATIVE,
                WorkArea.CONFIG,
                WorkArea.OTHER,
            ),
            report.sections.map { it.area },
        )
    }

    @Test
    fun totalsEverySectionAndFile() {
        val report = WorkReportBuilder.build(
            changes = listOf(
                change("app/src/main/java/com/enjirad/orqen/ui/OrqenApp.kt", additions = 40, deletions = 5),
                change("app/src/main/java/com/enjirad/orqen/ui/Theme.kt", additions = 2, deletions = 1),
                change("README.md", additions = 7, deletions = 3),
            ),
        )

        assertEquals(3, report.fileCount)
        assertEquals(49, report.additions)
        assertEquals(9, report.deletions)
        val ui = report.sections.first { it.area == WorkArea.INTERFACE }
        assertEquals(2, ui.files.size)
        assertEquals(42, ui.additions)
        assertEquals(6, ui.deletions)
    }

    @Test
    fun keepsTheOrderOfTheProjectWhenSortingFiles() {
        val report = WorkReportBuilder.build(
            changes = listOf(
                change("app/src/main/java/com/enjirad/orqen/ui/b.kt"),
                change("app/src/main/java/com/enjirad/orqen/ui/a.kt"),
            ),
        )

        assertEquals(
            listOf("app/src/main/java/com/enjirad/orqen/ui/a.kt", "app/src/main/java/com/enjirad/orqen/ui/b.kt"),
            report.files.map { it.path },
        )
    }

    @Test
    fun ignoresChangesTheUserAlreadyAccepted() {
        val report = WorkReportBuilder.build(
            changes = listOf(
                change("README.md", accepted = true),
                change("docs/USAGE.md"),
            ),
        )

        assertEquals(1, report.fileCount)
        assertEquals("docs/USAGE.md", report.files.single().path)
    }

    @Test
    fun keepsDistinctCommandsInOrderWithoutDuplicates() {
        val report = WorkReportBuilder.build(
            changes = emptyList(),
            commands = listOf(
                WorkReportStep("./gradlew   assembleDebug"),
                WorkReportStep("./gradlew assembleDebug"),
                WorkReportStep("./gradlew test"),
            ),
        )

        assertEquals(listOf("./gradlew assembleDebug", "./gradlew test"), report.steps.map { it.command })
    }

    @Test
    fun capsTheNumberOfReportedCommands() {
        val report = WorkReportBuilder.build(
            changes = emptyList(),
            commands = (1..20).map { WorkReportStep("command $it") },
        )

        assertEquals(6, report.steps.size)
        assertEquals("command 1", report.steps.first().command)
    }

    @Test
    fun marksAnEmptyRunAsEmptySoNoCardIsDrawn() {
        assertTrue(WorkReportBuilder.build(changes = emptyList()).isEmpty)
        assertFalse(WorkReportBuilder.build(changes = listOf(change("README.md"))).isEmpty)
    }

    @Test
    fun classifiesFilesThatShareANameButLiveInDifferentParts() {
        assertEquals(WorkArea.TESTS, WorkReportBuilder.areaOf("app/src/test/java/com/enjirad/orqen/ui/OrqenAppTest.kt"))
        assertEquals(WorkArea.INTERFACE, WorkReportBuilder.areaOf("app/src/main/java/com/enjirad/orqen/ui/OrqenApp.kt"))
        assertEquals(WorkArea.BUILD, WorkReportBuilder.areaOf(".github/workflows/android-build.yml"))
        assertEquals(WorkArea.DOCS, WorkReportBuilder.areaOf("CHANGELOG.md"))
        assertEquals(WorkArea.CONFIG, WorkReportBuilder.areaOf("orqen-update.json"))
        assertEquals(WorkArea.NATIVE, WorkReportBuilder.areaOf("app/src/main/cpp/orqen_spawn.c"))
        assertEquals(WorkArea.RESOURCES, WorkReportBuilder.areaOf("app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml"))
    }

    @Test
    fun keepsTheDurationThatTheRunReported() {
        val report = WorkReportBuilder.build(changes = emptyList(), durationMillis = 90_000L)

        assertEquals(90_000L, report.durationMillis)
    }
}
