package com.droiddeck.launcher.input

object SteamTouchFrame {
    data class Box(val left: Float, val top: Float, val width: Float, val height: Float)

    fun resolve(left: Float?, top: Float?, right: Float?, bottom: Float?, viewWidth: Float, viewHeight: Float): Box {
        if (left != null && top != null && right != null && bottom != null &&
            right > left && bottom > top && left >= 0f && top >= 0f && right <= viewWidth && bottom <= viewHeight) {
            return Box(left, top, right - left, bottom - top)
        }
        return Box(0f, 0f, viewWidth, viewHeight)
    }

    fun toX(box: Box, normalized: Float) = box.left + normalized * box.width

    fun toY(box: Box, normalized: Float) = box.top + normalized * box.height

    fun normalizeX(box: Box, x: Float) = (x - box.left) / box.width

    fun normalizeY(box: Box, y: Float) = (y - box.top) / box.height

    // Positions are relative to the picture, so a control in the bars is saved outside 0..1.
    fun placeX(box: Box, normalized: Float, viewWidth: Float) = toX(box, normalized).coerceIn(0f, viewWidth)

    fun placeY(box: Box, normalized: Float, viewHeight: Float) = toY(box, normalized).coerceIn(0f, viewHeight)

    fun dragX(box: Box, x: Float, viewWidth: Float) = normalizeX(box, x.coerceIn(0f, viewWidth))

    fun dragY(box: Box, y: Float, viewHeight: Float) = normalizeY(box, y.coerceIn(0f, viewHeight))
}
