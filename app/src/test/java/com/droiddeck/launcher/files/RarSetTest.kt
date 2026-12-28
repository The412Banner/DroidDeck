package com.droiddeck.launcher.files

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.io.IOException
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The fixtures were written by rar 6.24; new.part*.rar and old.r* hold a.txt and b.txt stored in volumes. */
class RarSetTest {
    @get:Rule val tmp = TemporaryFolder()

    private val newNames = listOf("new.part1.rar", "new.part2.rar", "new.part3.rar")
    private val oldNames = listOf("old.rar", "old.r00", "old.r01")

    private fun fixture(name: String): ByteArray = javaClass.classLoader!!.getResourceAsStream("rar/$name")!!.use { it.readBytes() }

    private fun put(folder: File, name: String, bytes: ByteArray = fixture(name)): File = File(folder, name).apply { writeBytes(bytes) }

    private fun set(names: List<String>): File = tmp.newFolder().also { folder -> names.forEach { put(folder, it) } }

    private fun reason(file: File): ArchiveException.Reason? = try {
        RarSet.of(file)
        null
    } catch (e: ArchiveException) {
        e.reason
    }

    /** A rar 4 volume holding nothing but its headers. */
    private fun volume(more: Boolean, ending: Boolean = true, flags: Int = 0x0001): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00))
        out.write(byteArrayOf(0, 0, 0x73, flags.toByte(), 0, 13, 0, 0, 0, 0, 0, 0, 0))
        if (ending) out.write(byteArrayOf(0, 0, 0x7B, if (more) 1 else 0, 0, 7, 0))
        return out.toByteArray()
    }

    @Test fun anyPartOpensTheWholeSetInOrder() {
        for (names in listOf(newNames, oldNames)) {
            val folder = set(names)
            for (name in names) {
                val rar = RarSet.of(File(folder, name))
                assertEquals(names, rar.parts.map { it.name })
                assertFalse(rar.locked)
            }
        }
    }

    @Test fun paddedNumbersAndOtherCasesAreTheSameSet() {
        val folder = tmp.newFolder()
        val names = listOf("Game.part01.rar", "game.part02.RAR", "game.Part03.rar")
        names.forEachIndexed { i, name -> put(folder, name, fixture(newNames[i])) }
        assertEquals(names, RarSet.of(File(folder, names[2])).parts.map { it.name })
    }

    @Test fun numbersSortByValueAndOldNamesRunOnPastR99() {
        val numbered = tmp.newFolder()
        for (n in 1..11) put(numbered, "x.part$n.rar", volume(more = n < 11))
        assertEquals((1..11).map { "x.part$it.rar" }, RarSet.of(File(numbered, "x.part10.rar")).parts.map { it.name })

        val old = tmp.newFolder()
        val names = listOf("x.rar") + (0..99).map { "x.r%02d".format(it) } + "x.s00"
        names.forEachIndexed { i, name -> put(old, name, volume(more = i < names.lastIndex)) }
        assertEquals(names, RarSet.of(File(old, "x.s00")).parts.map { it.name })
    }

    @Test fun aMissingPartIsNeverASilentlyShorterSet() {
        for (names in listOf(newNames, oldNames)) {
            for (gone in names.indices) {
                val folder = set(names)
                File(folder, names[gone]).delete()
                for (name in names - names[gone]) {
                    assertEquals("$name without ${names[gone]}", ArchiveException.Reason.MISSING_PART, reason(File(folder, name)))
                }
            }
        }
    }

    @Test fun whatFollowsTheLastVolumeIsNotPartOfTheSet() {
        val folder = set(newNames)
        put(folder, "new.part4.rar", fixture("plain5.rar"))
        assertEquals(newNames, RarSet.of(File(folder, newNames[0])).parts.map { it.name })
    }

    @Test fun aWholeArchiveStandsAloneWhateverItIsCalled() {
        val folder = tmp.newFolder()
        put(folder, "x.part1.rar", volume(more = true))
        val alone = put(folder, "x.part2.rar", fixture("plain5.rar"))
        assertEquals(listOf(alone), RarSet.of(alone).parts)
        val old = put(folder, "y.rar", fixture("plain4.rar"))
        put(folder, "y.r00", volume(more = false))
        assertEquals(listOf(old), RarSet.of(old).parts)
    }

    @Test fun aVolumeWithoutAnEndBlockGoesOnToTheNextName() {
        val folder = tmp.newFolder()
        put(folder, "x.rar", volume(more = false, ending = false))
        put(folder, "x.r00", volume(more = false, ending = false))
        assertEquals(2, RarSet.of(File(folder, "x.rar")).parts.size)
    }

    @Test fun aCutOrForeignPartDamagesTheSet() {
        val folder = set(newNames)
        put(folder, newNames[1], fixture(newNames[1]).copyOf(300))
        assertEquals(ArchiveException.Reason.DAMAGED, reason(File(folder, newNames[0])))
        put(folder, newNames[1], "not a rar".toByteArray())
        assertEquals(ArchiveException.Reason.DAMAGED, reason(File(folder, newNames[0])))
    }

    @Test fun lockedFilesAreToldFromPlainOnes() {
        val folder = tmp.newFolder()
        for (v in listOf(4, 5)) {
            assertFalse(RarSet.of(put(folder, "plain$v.rar")).locked)
            assertTrue(RarSet.of(put(folder, "password$v.rar")).locked)
            assertEquals(ArchiveException.Reason.LOCKED_RAR, reason(put(folder, "hidden$v.rar")))
        }
        assertEquals(FileFault.RAR_LOCKED, FileFault.of(ArchiveException(ArchiveException.Reason.LOCKED_RAR)))
        assertEquals(FileFault.PART_MISSING, FileFault.of(ArchiveException(ArchiveException.Reason.MISSING_PART)))
    }

    @Test fun malformedHeadersNeverThrowAnythingElse() {
        val folder = tmp.newFolder()
        val file = File(folder, "x.rar")
        val random = Random(1)
        val names = listOf("plain4.rar", "plain5.rar", "password4.rar", "password5.rar", "hidden4.rar", "hidden5.rar", "new.part2.rar", "old.r00")
        for (name in names) {
            val whole = fixture(name)
            for (length in 0..minOf(whole.size, 400)) {
                file.writeBytes(whole.copyOf(length))
                reason(file)
            }
            repeat(1500) {
                val bytes = whole.copyOf()
                repeat(1 + random.nextInt(6)) { bytes[8 + random.nextInt(minOf(bytes.size, 200) - 8)] = random.nextInt().toByte() }
                if (it % 3 == 0) bytes.fill(0xFF.toByte(), 8 + random.nextInt(40), 60)
                file.writeBytes(bytes)
                reason(file)
            }
        }
    }

    @Test fun partsAreFedOneAfterAnother() {
        val folder = set(newNames)
        val feed = RarSet.Feed(newNames.map { File(folder, it) })
        val out = ByteArrayOutputStream()
        feed.into(out)
        assertArrayEquals(newNames.fold(ByteArray(0)) { all, name -> all + fixture(name) }, out.toByteArray())
        assertNull(feed.failure)
    }

    @Test fun aPartThatCannotBeReadIsAFailureAndAClosedPipeIsNot() {
        val folder = set(newNames)
        val gone = RarSet.Feed(listOf(File(folder, newNames[0]), File(folder, "nothing")))
        gone.into(ByteArrayOutputStream())
        assertNotNull(gone.failure)
        val closed = RarSet.Feed(listOf(File(folder, newNames[0])))
        closed.into(object : OutputStream() {
            override fun write(b: Int) = throw IOException("Broken pipe")
        })
        assertNull(closed.failure)
    }

    @Test fun serviceBlocksOfRar4VolumesAreLeftOutOfTheStream() {
        val folder = tmp.newFolder()
        val service = byteArrayOf(0, 0, 0x7A, 0, 0x80.toByte(), 32, 0, 3, 0, 0, 0) + ByteArray(21) + byteArrayOf(9, 9, 9)
        val plain = volume(more = true)
        val end = plain.size - 7
        put(folder, "x.rar", plain.copyOf(end) + service + plain.copyOfRange(end, plain.size) + ByteArray(18))
        put(folder, "x.r00", volume(more = false))
        val out = ByteArrayOutputStream()
        RarSet.of(File(folder, "x.rar")).feed().into(out)
        assertArrayEquals(plain + volume(more = false), out.toByteArray())
    }

    @Test fun laterVolumesAreArchivesNamedForTheirSet() {
        assertEquals(ArchiveFormat.RAR, ArchiveFormat.of("x.r00"))
        assertEquals(ArchiveFormat.RAR, ArchiveFormat.of("x.S01"))
        assertNull(ArchiveFormat.of("x.z01"))
        assertNull(ArchiveFormat.of("x.v64"))
        assertNull(ArchiveFormat.of(".r00"))
        for (name in listOf("x.rar", "x.r00", "x.part1.rar", "x.part02.rar", "x.part113.rar")) assertEquals("x", ArchiveFormat.baseName(name))
    }
}
