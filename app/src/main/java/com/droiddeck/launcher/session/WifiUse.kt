package com.droiddeck.launcher.session

/**
 * Whether the Wi-Fi radio has to stay awake for the session. A download, a stream or an online game receives packets
 * steadily; a game played offline does not, and a radio that never saves power costs 0.1 to 0.5 W there.
 */
internal class WifiUse(@Volatile private var busyAtMs: Long) {
    private var packets = -1L
    private var readAtMs = 0L

    fun restart(nowMs: Long) {
        busyAtMs = nowMs
    }

    /** [received] counts the packets since the device started; a negative count means that Android does not tell. */
    fun stayAwake(nowMs: Long, received: Long): Boolean {
        val passed = nowMs - readAtMs
        if (received < 0 || packets >= 0 && passed > 0 && (received - packets) * 1000 >= BUSY_PER_SECOND * passed) busyAtMs = nowMs
        packets = received
        readAtMs = nowMs
        return nowMs - busyAtMs < QUIET_MS
    }

    companion object {
        const val POLL_MS = 3_000L
        const val BUSY_PER_SECOND = 10
        const val QUIET_MS = 60_000L
    }
}
