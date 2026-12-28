package com.droiddeck.launcher.core

import com.droiddeck.launcher.session.ProtonExtras
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DownloadBackupTest {
    private val files = "https://gitlab.com/api/v4/projects/droiddeck%2FDroidDeck-Components/packages/generic/release-files"
    private val lists = "https://gitlab.com/droiddeck/DroidDeck-Components/-/raw/main"
    private val releases = "https://gitlab.com/droiddeck/DroidDeck-CI/-/raw/main/releases/DroidDeck-Proton"

    private fun backup(url: String) = DownloadSource.backups(url).single()

    @Test fun aProjectFileHasTheSameTagAndNameInTheBackup() {
        assertEquals("$files/fex-2612-r34/fex.tzst",
            backup("https://github.com/Droid-Deck/DroidDeck-Components/releases/download/fex-2612-r34/fex.tzst"))
    }

    @Test fun aProjectListHasTheSamePathInTheBackup() {
        assertEquals("$lists/components.json", backup("https://raw.githubusercontent.com/Droid-Deck/DroidDeck-Components/main/components.json"))
        assertEquals("https://gitlab.com/droiddeck/DroidDeck-Companions/-/raw/main/screenshots/isaac-duo.png",
            backup("https://raw.githubusercontent.com/Droid-Deck/DroidDeck-Companions/main/screenshots/isaac-duo.png"))
    }

    @Test fun aReleaseLookupIsAFileInTheBackup() {
        val api = "https://api.github.com/repos/Droid-Deck/DroidDeck-Proton/releases"
        assertEquals("$releases/tags/DroidDeck-Proton-11-19.12.json", backup("$api/tags/DroidDeck-Proton-11-19.12"))
        assertEquals("$releases/all.json", backup("$api?per_page=15&page=1"))
        assertEquals("$releases/all.json", backup("$api?per_page=15"))
        assertEquals("$releases/none.json", backup("$api?per_page=15&page=2"))
    }

    @Test fun otherProjectsHaveNoBackup() {
        for (url in listOf(
            "https://github.com/GloriousEggroll/proton-ge-custom/releases/download/v1/a.tar.gz",
            "https://api.github.com/repos/CachyOS/proton-cachyos/releases",
            "https://api.github.com/repos/Droid-Deck/DroidDeck-Proton",
            "https://github.com/Droid-Deck/DroidDeck/pull/1",
        )) assertEquals(url, emptyList<String>(), DownloadSource.backups(url))
    }

    @Test fun theBackupComesAfterTheProject() {
        val url = "https://github.com/Droid-Deck/DroidDeck-Components/releases/download/a/b"
        val all = DownloadSource.candidates(url)
        assertEquals(url, all.first())
        assertEquals("$files/a/b", all.last())
        assertEquals(1, all.count(DownloadSource::isBackup))
        assertEquals(listOf(url, "$files/a/b"), Downloader.sources(url, null))
        assertTrue(DownloadSource.isBackup("$files/a/b"))
        assertTrue(DownloadSource.isBackup("$lists/fex.json"))
        assertTrue(DownloadSource.isBackup("$releases/all.json"))
        assertFalse(DownloadSource.isBackup(url))
    }

    @Test fun theWebsiteCanNameOtherBackupsButOnlyOverHttps() {
        fun entry(files: String) = """{"files":"$files","lists":"https://b/","releases":"https://c/"}"""
        val one = entry("https://a/{repo}/")
        assertEquals(listOf(DownloadSource.Backup("https://a/{repo}/", "https://b/", "https://c/")), DownloadSource.parseBackups("""{"backups":[$one]}"""))
        assertEquals(2, DownloadSource.parseBackups("""{"backups":[$one,$one]}""")?.size)
        for (bad in listOf("", "<html>", "{}", """{"backups":[]}""", """{"backups":[${entry("http://a/")}]}""", """{"backups":[${entry("https://a")}]}"""))
            assertNull(bad, DownloadSource.parseBackups(bad))
    }

    @Test fun aReleaseIsOnlyWithdrawnWhileItsRepositoryAnswers() {
        val tool = ProtonExtras.tools.first { it.id == ProtonExtras.OWN }
        assertFalse(ProtonExtras.releaseGone(tool, "x") { true })
        assertTrue(ProtonExtras.releaseGone(tool, "x") { "/tags/" in it })
        assertFalse(ProtonExtras.releaseGone(tool, "x") { if ("/tags/" in it) true else null })
        assertFalse(ProtonExtras.releaseGone(tool, "x") { false })
    }
}
