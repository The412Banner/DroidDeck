package com.droiddeck.launcher.input

internal object RemoteSlots {
    @JvmStatic
    fun choose(first: Int, preferred: Int, owners: IntArray): Int {
        if (first !in owners.indices) return -1
        if (preferred == 0) return first
        return (first + 1 until owners.size).firstOrNull { owners[it] == PadBridge.NO_CONTROLLER } ?: -1
    }
}
