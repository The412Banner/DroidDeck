package com.droiddeck.launcher.session

internal object SessionVisibilityPolicy {
    fun shouldCloseSecondScreenOnStop(
        screenOff: Boolean,
        dockedDrawerOpen: Boolean,
        attachmentPickerOpen: Boolean,
    ): Boolean = !screenOff && !(dockedDrawerOpen && attachmentPickerOpen)

    fun isHidden(
        activityStarted: Boolean,
        defaultDisplayOn: Boolean,
        activityOnDefaultDisplay: Boolean,
        activityDisplayOn: Boolean,
        xrActivityVisible: Boolean = false,
    ): Boolean = !sessionHasVisibleSurface(
        panelVisible = activityStarted,
        screenOn = if (activityOnDefaultDisplay) defaultDisplayOn else activityDisplayOn,
        xrVisible = xrActivityVisible,
    )

    fun topTakeBackDelayMs(now: Long, lostAt: Long, takenBackAt: Long, pageOpenedAt: Long): Long {
        val pageOpening = pageOpenedAt > 0L && lostAt - pageOpenedAt in 0 until PAGE_OPENING_MS
        val settled = lostAt + if (pageOpening) PAGE_SETTLE_MS else TOP_SETTLE_MS
        return (maxOf(settled, takenBackAt + TOP_TAKE_BACK_GAP_MS) - now).coerceAtLeast(0L)
    }

    fun leftFocusTakeBackDue(leftForMs: Long, timesLeft: Int, pressureReadable: Boolean): Boolean =
        !pressureReadable && leftForMs >= (LEFT_FOCUS_MS shl (timesLeft - 1).coerceIn(0, 2))

    private const val LEFT_FOCUS_MS = 20_000L
    private const val PAGE_OPENING_MS = 1_500L
    private const val PAGE_SETTLE_MS = 500L
    private const val TOP_SETTLE_MS = 40L
    private const val TOP_TAKE_BACK_GAP_MS = 250L
}
