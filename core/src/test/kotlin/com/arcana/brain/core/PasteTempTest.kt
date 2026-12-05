package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PasteTempTest {
    @Test fun aFolderOfAnArcanaThatStillRunsIsNeverSweptHoweverOldItsFilesAreUnlessItIsAncient() {
        val tmp = Files.createTempDirectory("tmp")
        val mine = PasteTemp.newDir(tmp).also { Files.write(it.resolve("clipboard-a.png"), byteArrayOf(1)) }
        val gone = Files.createDirectories(PasteTemp.root(tmp).resolve("999999-dead")).also { Files.write(it.resolve("clipboard-b.png"), byteArrayOf(1)) }
        val alive = setOf(ProcessHandle.current().pid())
        Files.setLastModifiedTime(mine, FileTime.from(Instant.now().minusSeconds(3 * 86400)))
        assertEquals(1, PasteTemp.sweep(tmp, alive = { it in alive }))
        assertTrue(Files.exists(mine) && !Files.exists(gone), "a running Arcana keeps its pictures, even from days ago; a dead one's go")
        Files.setLastModifiedTime(mine, FileTime.from(Instant.now().minusSeconds(10 * 86400)))
        assertEquals(1, PasteTemp.sweep(tmp, alive = { it in alive }))
        assertTrue(!Files.exists(mine), "a folder older than a week goes even if its id is alive (the id may belong to something else now)")
    }

    @Test fun legacyFoldersAndStrangersAreHandledSafely() {
        val tmp = Files.createTempDirectory("tmp")
        val legacy = Files.createDirectory(tmp.resolve("arcana-paste-123")).also { Files.setLastModifiedTime(it, FileTime.from(Instant.now().minusSeconds(3 * 86400))) }
        val freshLegacy = Files.createDirectory(tmp.resolve("arcana-paste-456"))
        val other = Files.createDirectory(tmp.resolve("something-else")).also { Files.setLastModifiedTime(it, FileTime.from(Instant.now().minusSeconds(30 * 86400))) }
        val stray = Files.createDirectories(PasteTemp.root(tmp).resolve("not-a-pid"))
        assertEquals(2, PasteTemp.sweep(tmp, alive = { true }))
        assertTrue(!Files.exists(legacy) && !Files.exists(stray) && Files.exists(freshLegacy) && Files.exists(other), "only Arcana's own old folders go; nothing else in the temp folder is touched")
        assertEquals(0, PasteTemp.sweep(Files.createTempDirectory("empty")), "nothing there, nothing to do")
    }

    @Test fun theStorageListNamesThePicturesSoTheUserCanSeeAndClearThem() {
        val area = Storage.areas(Files.createTempDirectory("cfg")).first { it.id == Storage.PASTE_TEMP }
        assertTrue(area.prunable && area.path == PasteTemp.root())
    }
}
