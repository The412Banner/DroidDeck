package com.droiddeck.launcher.frontend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LibraryInstallStampTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `installs, updates and shortcuts change it, play does not`() {
        val library = tmp.newFolder("library")
        val config = tmp.newFolder("config")
        val steamapps = File(library, "steamapps").apply { mkdirs() }
        val stamp = { Library.installStamp(listOf(library, File(library, "gone")), config) }
        val manifest = File(steamapps, "appmanifest_10.acf").apply { writeText("one") }

        val first = stamp()
        File(steamapps, "compatdata").mkdirs()
        assertEquals(first, stamp())

        manifest.writeText("one, updated")
        val updated = stamp()
        assertNotEquals(first, updated)

        File(steamapps, "appmanifest_20.acf").writeText("two")
        val installed = stamp()
        assertNotEquals(updated, installed)

        File(config, "shortcuts.vdf").writeText("shortcut")
        assertNotEquals(installed, stamp())
    }
}
