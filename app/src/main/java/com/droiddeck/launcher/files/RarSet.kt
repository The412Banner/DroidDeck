package com.droiddeck.launcher.files

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile

/** A rar archive as the files it is made of, first to last. [locked] when some of what it holds needs a password. */
internal class RarSet(val parts: List<File>, val locked: Boolean, private val services: Map<File, List<LongRange>> = emptyMap()) {
    /** [more] when another volume follows, [cut] when the file ends before the archive in it does. */
    private class Volume(
        val volume: Boolean = false, val more: Boolean = false, val ended: Boolean = false,
        val cut: Boolean = false, val locked: Boolean = false, val hidden: Boolean = false,
        val services: List<LongRange> = emptyList(),
    )

    fun feed() = Feed(parts, services)

    /**
     * Writes the parts one after another, which is how libarchive reads a set from a pipe. It loses its place at the
     * recovery record of a rar 4 volume, so [services], the byte ranges that hold none of the files, are left out.
     */
    class Feed(private val parts: List<File>, private val services: Map<File, List<LongRange>> = emptyMap()) {
        /** A part that could not be read. What went wrong on the reading end is not one. */
        @Volatile var failure: IOException? = null
            private set

        fun into(out: OutputStream) {
            val buffer = ByteArray(256 * 1024)
            for (part in parts) {
                val input = reading { part.inputStream() } ?: return
                input.use {
                    var at = 0L
                    for (skip in services[part].orEmpty() + listOf(Long.MAX_VALUE..Long.MAX_VALUE)) {
                        while (at < skip.first) {
                            val read = reading { input.read(buffer, 0, minOf(buffer.size.toLong(), skip.first - at).toInt()) } ?: return
                            if (read < 0) break
                            try {
                                out.write(buffer, 0, read)
                            } catch (_: IOException) {
                                return
                            }
                            at += read
                        }
                        if (skip.first == Long.MAX_VALUE) break
                        at = skip.last + 1
                        reading { input.channel.position(at) } ?: return
                    }
                }
            }
        }

        private inline fun <T> reading(block: () -> T): T? = try {
            block()
        } catch (e: IOException) {
            failure = e
            null
        }
    }

    companion object {
        private val NUMBERED = Regex("^(.+)[.]part([0-9]{1,9})[.]rar$", RegexOption.IGNORE_CASE)
        private val OLD_LATER = Regex("^(.+)[.][r-z][0-9]{2}$", RegexOption.IGNORE_CASE)
        private const val MOST_HEADER = 2L * 1024 * 1024

        /** The whole set [opened] belongs to. Throws when a part is missing or the names of what is inside are locked. */
        fun of(opened: File): RarSet {
            val own = read(opened)
            val old = OLD_LATER.matches(opened.name)
            if (!own.volume) {
                if (own.hidden) throw ArchiveException(ArchiveException.Reason.LOCKED_RAR)
                return RarSet(listOf(opened), own.locked)
            }
            val name = names(opened, old)
            val parts = ArrayList<File>()
            var locked = false
            val services = HashMap<File, List<LongRange>>()
            var number = 0
            var file = name(0) ?: throw ArchiveException(ArchiveException.Reason.MISSING_PART)
            while (true) {
                val volume = read(file)
                if (volume.hidden) throw ArchiveException(ArchiveException.Reason.LOCKED_RAR)
                if (volume.cut || !volume.volume) throw ArchiveException(ArchiveException.Reason.DAMAGED, file.name)
                parts += file
                services[file] = volume.services
                locked = locked || volume.locked
                // Archives older than the end block only say a file goes on, so without either the next name decides.
                if (!volume.more && (volume.ended || name(number + 1) == null)) break
                file = name(++number) ?: throw ArchiveException(ArchiveException.Reason.MISSING_PART)
            }
            return RarSet(parts, locked, services)
        }

        /** The file that is each volume, counted from 0, of the set [opened] is named as part of. */
        private fun names(opened: File, old: Boolean): (Int) -> File? {
            val folder = opened.absoluteFile.parentFile
            val numbered = NUMBERED.find(opened.name)
            val stem = numbered?.groupValues?.get(1) ?: opened.name.substringBeforeLast('.')
            // Names that differ only in case are one set on shared storage; an exact one still wins.
            val beside = folder?.list().orEmpty().sortedBy { it.startsWith(stem) }
            val found = HashMap<Int, String>()
            for (name in beside) {
                if (numbered != null) {
                    val match = NUMBERED.find(name) ?: continue
                    if (match.groupValues[1].equals(stem, true)) found[match.groupValues[2].toInt() - 1] = name
                } else {
                    if (name.length < stem.length + 4 || !name.regionMatches(0, stem, 0, stem.length, true) || name[stem.length] != '.') continue
                    val end = name.substring(stem.length + 1).lowercase()
                    when {
                        end == "rar" || !old && end == opened.extension.lowercase() -> found[0] = name
                        end.length == 3 && end[0] in 'r'..'z' && end[1] in '0'..'9' && end[2] in '0'..'9' ->
                            found[(end[0] - 'r') * 100 + end.substring(1).toInt() + 1] = name
                    }
                }
            }
            if (numbered == null && !old) found[0] = opened.name
            return { number -> found[number]?.let { File(folder, it) } }
        }

        private fun read(file: File): Volume = try {
            RandomAccessFile(file, "r").use { input ->
                val signature = ByteArray(8)
                val got = input.read(signature)
                fun starts(vararg bytes: Int) = got >= bytes.size && bytes.indices.all { signature[it] == bytes[it].toByte() }
                when {
                    starts(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00) -> rar4(input)
                    starts(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00) -> rar5(input)
                    else -> Volume(cut = true)
                }
            }
        } catch (e: FileNotFoundException) {
            if (file.exists()) throw e
            throw ArchiveException(ArchiveException.Reason.MISSING_PART, cause = e)
        }

        private fun rar4(input: RandomAccessFile): Volume {
            val length = input.length()
            var at = 7L
            var volume = false
            var splitAfter = false
            var locked = false
            val services = ArrayList<LongRange>()
            val base = ByteArray(7)
            fun result(more: Boolean = splitAfter, ended: Boolean = false, cut: Boolean = false) =
                Volume(volume, more, ended, cut, locked, services = services)
            while (at < length) {
                if (length - at < base.size) return result(cut = true)
                input.seek(at)
                input.readFully(base)
                val type = base[2].toInt() and 0xFF
                val flags = le(base, 3, 2).toInt()
                val size = le(base, 5, 2).toInt()
                if (size < base.size || size > length - at) return result(cut = true)
                val header = ByteArray(size - base.size)
                input.readFully(header)
                var data = 0L
                if (flags and 0x8000 != 0 || type == 0x74 || type == 0x7A) {
                    if (header.size < 4) return result(cut = true)
                    data = le(header, 0, 4)
                }
                if ((type == 0x74 || type == 0x7A) && flags and 0x100 != 0) {
                    if (header.size < 29) return result(cut = true)
                    val high = le(header, 25, 4)
                    if (high > Int.MAX_VALUE) return result(cut = true)
                    data += high shl 32
                }
                when (type) {
                    0x73 -> {
                        volume = flags and 0x0001 != 0
                        if (flags and 0x0080 != 0) return Volume(volume, locked = true, hidden = true)
                    }
                    0x74 -> {
                        if (flags and 0x0004 != 0) locked = true
                        splitAfter = flags and 0x0002 != 0
                    }
                    0x7B -> {
                        // Volumes with a recovery record are padded past their end, which derails the pipe too.
                        services += at + size until length
                        return result(more = splitAfter || flags and 0x0001 != 0, ended = true)
                    }
                }
                if (data > length - at - size) return result(cut = true)
                // The old protect block and the newer service blocks.
                if (type == 0x78 || type == 0x7A) services += at until at + size + data
                at += size + data
            }
            return result()
        }

        private fun rar5(input: RandomAccessFile): Volume {
            val length = input.length()
            var at = 8L
            var volume = false
            var splitAfter = false
            var locked = false
            fun cut() = Volume(volume, splitAfter, cut = true, locked = locked)
            while (at < length) {
                input.seek(at)
                val start = ByteArray(minOf(14L, length - at).toInt())
                input.readFully(start)
                val sizes = Cursor(start, 4)
                val size = sizes.number() ?: return cut()
                if (size < 2 || size > MOST_HEADER || size > length - at - sizes.at) return cut()
                val header = ByteArray(size.toInt())
                input.seek(at + sizes.at)
                input.readFully(header)
                val fields = Cursor(header, 0)
                val type = fields.number() ?: return cut()
                val flags = fields.number() ?: return cut()
                val extra = if (flags and 1L != 0L) fields.number() ?: return cut() else 0L
                val data = if (flags and 2L != 0L) fields.number() ?: return cut() else 0L
                if (extra > header.size - fields.at) return cut()
                when (type) {
                    1L -> volume = (fields.number() ?: return cut()) and 1L != 0L
                    2L -> {
                        splitAfter = flags and 0x10L != 0L
                        if (encrypts(Cursor(header, header.size - extra.toInt()))) locked = true
                    }
                    4L -> return Volume(volume, locked = true, hidden = true)
                    5L -> {
                        val more = (fields.number() ?: return cut()) and 1L != 0L
                        return Volume(volume, more || splitAfter, ended = true, locked = locked)
                    }
                }
                val next = at + sizes.at + size
                if (data > length - next) return cut()
                at = next + data
            }
            return cut()
        }

        /** Whether the extra area that starts at [records] has a file encryption record. */
        private fun encrypts(records: Cursor): Boolean {
            while (true) {
                val size = records.number() ?: return false
                val start = records.at
                if (size < 1 || size > records.bytes.size - start) return false
                if (records.number() == 1L) return true
                records.at = start + size.toInt()
            }
        }

        /** Reads rar5's variable length numbers, giving null past the end or past what a Long holds. */
        private class Cursor(val bytes: ByteArray, var at: Int) {
            fun number(): Long? {
                var value = 0L
                var shift = 0
                while (at < bytes.size && shift < 63) {
                    val byte = bytes[at++].toInt()
                    value = value or ((byte and 0x7F).toLong() shl shift)
                    if (byte and 0x80 == 0) return value
                    shift += 7
                }
                return null
            }
        }

        private fun le(bytes: ByteArray, at: Int, count: Int): Long =
            (0 until count).fold(0L) { value, i -> value or ((bytes[at + i].toLong() and 0xFF) shl (8 * i)) }
    }
}
