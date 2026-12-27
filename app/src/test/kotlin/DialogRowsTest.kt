package com.arcana.brain.app

import com.arcana.brain.app.screens.dialogRows
import kotlin.test.Test
import kotlin.test.assertEquals

/** A dialog counts its rows as they are drawn, so its buttons stay on the screen. */
class DialogRowsTest {
    @Test fun aCommandOfManyLinesIsCutByRows() {
        assertEquals(listOf("$ cat <<'E'", "a", "… 3 more lines"), dialogRows(listOf("$ cat <<'E'\na\nb\nc\nE"), 3))
        assertEquals(listOf("a", "b"), dialogRows(listOf("a\r\nb"), 5))
    }
}
