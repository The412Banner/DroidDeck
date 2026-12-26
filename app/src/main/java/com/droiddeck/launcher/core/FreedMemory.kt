package com.droiddeck.launcher.core

import android.os.Debug

/**
 * Android's allocator returns the pages of freed blocks only while the same size is still being freed, so what a burst
 * of work leaves behind stays resident for the whole game.
 */
internal object FreedMemory {
    private const val STEP_KB = 48L * 1024
    private val status = KernelFile("/proc/self/status")
    private val buffer = ByteArray(4096)
    private val anonKey = "RssAnon:".toByteArray()
    private val keeper = Keeper(::heldKb, ::nativePurge)

    init {
        System.loadLibrary("sdnative")
    }

    /** Purges only once [STEP_KB] more is held than the last purge could not give back. */
    internal class Keeper(private val heldKb: () -> Long?, private val purge: () -> Boolean) {
        private var floorKb = 0L

        fun check(): Boolean {
            val held = heldKb() ?: return false
            if (held < floorKb + STEP_KB) {
                floorKb = minOf(floorKb, held).coerceAtLeast(0)
                return false
            }
            val purged = purge()
            floorKb = (heldKb() ?: held).coerceAtLeast(0)
            return purged
        }
    }

    @Synchronized fun check() = keeper.check()

    // Resident memory that neither heap is using.
    private fun heldKb(): Long? {
        val size = status.read(buffer)
        var line = 0
        while (line < size) {
            val end = ProcBytes.lineEnd(buffer, line, size)
            if (ProcBytes.startsWith(buffer, line, end, anonKey)) {
                val anon = ProcBytes.kbValue(buffer, line + anonKey.size, end)
                if (anon < 0) return null
                return anon - (Debug.getNativeHeapAllocatedSize() + Runtime.getRuntime().totalMemory()) / 1024
            }
            line = end + 1
        }
        return null
    }

    @JvmStatic private external fun nativePurge(): Boolean
}
