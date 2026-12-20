package com.arcana.brain.app

import com.arcana.brain.core.AppConfig
import com.arcana.brain.core.ChatStore
import com.arcana.brain.core.ConfigStore
import com.arcana.brain.core.EventStore
import com.arcana.brain.core.LaunchFolder
import com.arcana.brain.core.ToolUseStore
import com.arcana.brain.core.UsageStore
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Started in a project folder, Arcana works there for that session only: the Working folder of Settings stays in the file ([LaunchFolder]). */
class SessionFolderTest {
    private val dir: Path = Files.createTempDirectory("arcana-session-folder")
    private val project: Path = LaunchFolder.norm(Files.createDirectories(dir.resolve("MyProject/ProjectOne")))
    private val store = ConfigStore(dir.resolve("config.json"))

    private fun app(config: AppConfig): AppContext {
        store.save(config)
        return AppContext(store, UsageStore(dir.resolve("usage.jsonl")), ToolUseStore(dir.resolve("tool-usage.jsonl")), ChatStore(dir.resolve("chats")), EventStore(dir.resolve("events.jsonl")), launchFolder = project)
    }

    @Test fun aNewFolderIsAskedAbout_andYesWorksThere_withoutChangingTheSavedFolder() {
        val app = app(AppConfig(projectFolder = "~/ArcanaRuns"))
        assertEquals(project, app.askFolder)
        assertEquals("~/ArcanaRuns", app.config.projectFolder)
        app.answerFolder(true)
        assertNull(app.askFolder)
        assertEquals(project.toString(), app.config.projectFolder)
        assertEquals("~/ArcanaRuns", store.load().projectFolder)
        assertEquals(listOf(project.toString()), store.load().trustedFolders)
    }

    @Test fun noStartsWithoutAWorkingFolder() {
        val app = app(AppConfig(projectFolder = "~/ArcanaRuns"))
        app.answerFolder(false)
        assertEquals("", app.config.projectFolder)
        assertEquals("~/ArcanaRuns", store.load().projectFolder)
        assertEquals(emptyList(), store.load().trustedFolders)
    }

    @Test fun aTrustedFolderOpensAtOnce_andOtherSettingsAreStillSaved() {
        val app = app(AppConfig(projectFolder = "~/ArcanaRuns", trustedFolders = listOf(project.toString())))
        assertNull(app.askFolder)
        assertEquals(project.toString(), app.config.projectFolder)
        app.update(app.config.copy(theme = "light"))
        assertEquals("light", store.load().theme)
        assertEquals("~/ArcanaRuns", store.load().projectFolder)
        assertEquals(project.toString(), app.config.projectFolder)
    }

    @Test fun choosingAnotherFolderInSettings_savesIt_andEndsTheSessionFolder() {
        val app = app(AppConfig(projectFolder = "~/ArcanaRuns", trustedFolders = listOf(project.toString())))
        app.update(app.config.copy(projectFolder = "~/Other"))
        assertEquals("~/Other", store.load().projectFolder)
        assertNull(app.sessionFolder)
    }
}
