package com.droiddeck.launcher.core

import java.io.File

object MemoryStall {
    private const val FULL_AVG10 = 0.5

    private val pressure = File("/proc/pressure/memory")

    val readable: Boolean by lazy { runCatching { pressure.readText().isNotEmpty() }.getOrDefault(false) }

    fun now(): Boolean = runCatching { stalling(pressure.readText()) }.getOrDefault(false)

    fun stalling(pressure: String): Boolean = pressure.lineSequence()
        .firstOrNull { it.startsWith("full ") }
        ?.split(' ')
        ?.firstOrNull { it.startsWith("avg10=") }
        ?.removePrefix("avg10=")
        ?.toDoubleOrNull()
        ?.let { it >= FULL_AVG10 } ?: false
}
