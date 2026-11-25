package com.bleural.croissant.backup

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RestoreOutcomeTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file() = File(tmp.root, "restore-outcome.json")

    @Test
    fun aRestoreOpensTheBackupPageOnTheFirstStartOnly() {
        val f = file()
        RestoreOutcome("2026-11-06-1352.zip", ok = true).write(f)
        assertTrue(RestoreOutcome.showOnce(f))
        assertFalse(RestoreOutcome.showOnce(f))
        assertFalse(RestoreOutcome.showOnce(f))
    }

    @Test
    fun aFailedRestoreAlsoOpensItOnce() {
        val f = file()
        RestoreOutcome.failed("a.zip", "needs 0.2.0 or newer").write(f)
        assertTrue(RestoreOutcome.showOnce(f))
        assertFalse(RestoreOutcome.showOnce(f))
    }

    @Test
    fun noOutcomeOpensNothing() {
        assertFalse(RestoreOutcome.showOnce(file()))
    }

    @Test
    fun aFileFromBeforeShownOpensItOnce() {
        // What a C1 restored by an earlier version has: no `shown` key.
        val f = file()
        f.writeText("""{"name":"2026-11-06-1352.zip","ok":true}""")
        assertTrue(RestoreOutcome.showOnce(f))
        assertFalse(RestoreOutcome.showOnce(f))
    }

    @Test
    fun markingItShownKeepsWhatTheCliReads() {
        val f = file()
        RestoreOutcome.failed("a.zip", "the serial differs").write(f)
        RestoreOutcome.showOnce(f)
        val o = JSONObject(f.readText())
        assertEquals("a.zip", o.getString("name"))
        assertFalse(o.getBoolean("ok"))
        assertEquals("the serial differs", o.getString("error"))
        assertEquals(RestoreOutcome("a.zip", false, "the serial differs", shown = true), RestoreOutcome.read(f))
    }
}
