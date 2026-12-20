package com.arcana.brain.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** Started in the home folder nothing changes; started in a project it is that session's Working folder, asked about once ([LaunchFolder]). */
class LaunchFolderTest {
    private val home = Files.createTempDirectory("home-")
    private val project = Files.createDirectories(home.resolve("MyProject/ProjectOne"))

    @Test fun startedInTheHomeFolder_keepsTheSettings() =
        assertEquals(LaunchFolder.Choice.Keep, LaunchFolder.choose(home, home, "~/ArcanaRuns", emptyList()))

    @Test fun startedInANewFolder_asksFirst() =
        assertEquals(LaunchFolder.Choice.Ask(LaunchFolder.norm(project)), LaunchFolder.choose(project, home, "", emptyList()))

    @Test fun startedInATrustedFolder_worksThereAtOnce() =
        assertEquals(LaunchFolder.Choice.Use(LaunchFolder.norm(project)), LaunchFolder.choose(project, home, "/elsewhere", listOf(project.toString())))

    @Test fun aTrustedFolderMayBeWrittenWithATrailingSlashOrDots() =
        assertEquals(LaunchFolder.Choice.Use(LaunchFolder.norm(project)), LaunchFolder.choose(project, home, "", listOf("$project/../ProjectOne/")))

    @Test fun startedInTheWorkingFolderAlreadySet_changesNothing() =
        assertEquals(LaunchFolder.Choice.Keep, LaunchFolder.choose(project, home, project.toString(), emptyList()))

    @Test fun aLinkToTheHomeFolderIsTheHomeFolder() {
        val link = Files.createSymbolicLink(Files.createTempDirectory("links-").resolve("home"), home)
        assertEquals(LaunchFolder.Choice.Keep, LaunchFolder.choose(link, home, "", emptyList()))
    }

    @Test fun noFolderOrAMissingOne_keepsTheSettings() {
        assertEquals(LaunchFolder.Choice.Keep, LaunchFolder.choose(null, home, "", emptyList()))
        assertEquals(LaunchFolder.Choice.Keep, LaunchFolder.choose(home.resolve("gone"), home, "", emptyList()))
    }
}
