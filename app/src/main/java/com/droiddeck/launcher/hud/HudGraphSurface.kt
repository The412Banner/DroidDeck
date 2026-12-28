package com.droiddeck.launcher.hud

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout

/** Draws the frame time line, the same way for the HUD's own view and for its surface. */
internal class HudGraphLine {
    class Style(val color: Int, val width: Float, val glowWidth: Float) {
        val glow = Color.argb(56, Color.red(color), Color.green(color), Color.blue(color))
    }

    private val path = Path()
    private val points = FloatArray(FrameStats.GRAPH_FRAMES * 2)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    fun draw(canvas: Canvas, rect: RectF, frametimes: FloatArray, style: Style) {
        points(rect, frametimes, points)
        path.rewind()
        path.moveTo(points[0], points[1])
        for (i in 2 until points.size step 2) path.lineTo(points[i], points[i + 1])
        if (style.glowWidth > 0f) {
            paint.strokeWidth = style.glowWidth
            paint.color = style.glow
            canvas.drawPath(path, paint)
        }
        paint.strokeWidth = style.width
        paint.color = style.color
        canvas.drawPath(path, paint)
    }

    companion object {
        private const val CLIP_MS = 49.9f

        fun points(rect: RectF, frametimes: FloatArray, out: FloatArray) {
            val step = rect.width() / (frametimes.size - 1)
            for (i in frametimes.indices) {
                out[2 * i] = rect.left + i * step
                out[2 * i + 1] = rect.bottom - minOf(frametimes[i], CLIP_MS) / FrameStats.GRAPH_MAX_MS * rect.height()
            }
        }
    }
}

/**
 * The HUD's frame time graph on a small surface of its own between the game and the window, drawn by the CPU.
 *
 * It changes with every frame of the game. In the window, each change is GPU work that queues behind a game that keeps
 * the GPU busy, and on some devices the display takes the window before that work is done and shows the game late.
 *
 * Display hardware does not turn a buffer that the CPU drew. On a panel that is mounted sideways the graph is therefore
 * drawn turned already; otherwise Android would put the screen together on the GPU for each change.
 */
@SuppressLint("ViewConstructor")
internal class HudGraphSurface(context: Context) : SurfaceView(context), SurfaceHolder.Callback2 {
    class Look(
        val background: Bitmap, val graph: RectF, val scale: Float, val style: HudGraphLine.Style, val frametimes: FloatArray,
    )

    /** Held while the surface is drawn on, which can wait for the display: the main thread takes it only when the surface comes or goes. */
    private val drawing = Any()
    private val lock = Any()
    private var look: Look? = null
    private var ready = false
    private var size = 0 to 0
    private var wantedTurn = 0
    private var turn = 0
    private var buffers: Triple<Int, Int, Int>? = null
    private var frametimes = FloatArray(FrameStats.GRAPH_FRAMES)
    private var drawn = FloatArray(FrameStats.GRAPH_FRAMES)
    private val points = FloatArray(FrameStats.GRAPH_FRAMES * 2)
    private val toBuffer = Matrix()
    private var behind: Bitmap? = null
    private var behindOf: Any? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private val drawNow = Runnable {
        val drawnFor = generation
        if (!drawFrame()) post { if (generation == drawnFor) onDrawn(false) }
    }

    private var area: Rect? = null
    private var steadySinceMs = 0L
    @Volatile private var generation = 0

    /** Whether the graph is shown here, so that the window need not redraw for it. */
    var live = false
        private set

    /** The surface was given up because it could not be drawn: the window has to show the graph again. */
    var onLost: (() -> Unit)? = null

    init {
        setZOrderMediaOverlay(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        holder.addCallback(this)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.GONE
    }

    /** Shows the surface over [wanted] once that has not moved for a moment; null while the HUD moves or has no graph. */
    fun place(wanted: Rect?, nowMs: Long, look: () -> Look?) {
        if (wanted != area) {
            area = wanted?.let(::Rect)
            steadySinceMs = nowMs
            hide()
            return
        }
        if (wanted == null || visibility == View.VISIBLE || nowMs - steadySinceMs < STEADY_MS) return
        setLook(look() ?: return)
        layoutParams = (layoutParams as FrameLayout.LayoutParams).apply {
            width = wanted.width(); height = wanted.height()
        }
        x = wanted.left.toFloat()
        y = wanted.top.toFloat()
        visibility = View.VISIBLE
    }

    fun hide() {
        live = false
        if (visibility != View.GONE) visibility = View.GONE
    }

    fun setLook(next: Look) {
        synchronized(lock) {
            look = next
            next.frametimes.copyInto(frametimes)
        }
        if (live) redraw()
    }

    fun redraw(frames: FrameStats? = null) {
        val turned = displayTurn()
        synchronized(lock) {
            wantedTurn = turned
            frames?.graph(frametimes)
        }
        handler?.let { it.removeCallbacks(drawNow); it.post(drawNow) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        thread = HandlerThread("hud-graph").also { it.start(); handler = Handler(it.looper) }
    }

    override fun onDetachedFromWindow() {
        live = false
        super.onDetachedFromWindow()
        handler = null
        thread?.quitSafely()
        thread = null
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        generation++
        synchronized(drawing) {
            buffers = null
            synchronized(lock) { ready = true }
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val turned = displayTurn()
        synchronized(lock) { size = width to height; wantedTurn = turned }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        live = false
        generation++
        synchronized(drawing) { synchronized(lock) { ready = false } }
    }

    override fun surfaceRedrawNeeded(holder: SurfaceHolder) = Unit

    override fun surfaceRedrawNeededAsync(holder: SurfaceHolder, drawingFinished: Runnable) {
        val queue = handler
        if (queue == null) { drawingFinished.run(); return }
        val drawnFor = generation
        queue.post {
            val shown = drawFrame()
            drawingFinished.run()
            post { if (generation == drawnFor) onDrawn(shown) }
        }
    }

    private fun onDrawn(shown: Boolean) {
        if (visibility != View.VISIBLE) return
        if (shown) { live = true; return }
        hide()
        steadySinceMs = SystemClock.uptimeMillis() + RETRY_MS
        onLost?.invoke()
    }

    private fun drawFrame(): Boolean = synchronized(drawing) {
        val shown: Look
        val width: Int
        val height: Int
        val wanted: Int
        synchronized(lock) {
            shown = look ?: return false
            if (!ready) return false
            frametimes.copyInto(drawn)
            width = size.first
            height = size.second
            wanted = wantedTurn
        }
        turnBuffers(width, height, wanted)
        HudGraphLine.points(shown.graph, drawn, points)
        val style = shown.style
        runCatching {
            val picture = behind(shown, width, height)
            toBuffer.mapPoints(points)
            HudFrames.nativeDrawGraph(
                holder.surface, picture, points, style.glowWidth * shown.scale, style.glow, style.width * shown.scale, style.color,
            )
        }.getOrDefault(false)
    }

    /** What lies behind the line, turned like the buffers; also sets how the line's points get there. */
    private fun behind(shown: Look, width: Int, height: Int): Bitmap {
        val of = Triple(shown, buffers, turn)
        behind?.let { if (behindOf == of) return it }
        val sideways = turn == 90 || turn == 270
        val turned = turned(turn, width, height)
        toBuffer.setScale(shown.scale, shown.scale)
        toBuffer.postConcat(turned)
        return Bitmap.createBitmap(if (sideways) height else width, if (sideways) width else height, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawBitmap(shown.background, turned, null)
            behind = it
            behindOf = of
        }
    }

    private fun turnBuffers(width: Int, height: Int, wanted: Int) {
        val next = Triple(width, height, wanted)
        if (buffers == next || width <= 0 || height <= 0) return
        buffers = next
        val sideways = wanted == 90 || wanted == 270
        val set = runCatching {
            HudFrames.nativeSetBuffers(holder.surface, if (sideways) height else width, if (sideways) width else height, undo(wanted))
        }.getOrDefault(false)
        if (!set) runCatching { HudFrames.nativeSetBuffers(holder.surface, width, height, 0) }
        turn = if (set) wanted else 0
    }

    private fun displayTurn(): Int {
        if (Build.VERSION.SDK_INT >= 32) rootSurfaceControl?.let {
            return when (it.bufferTransformHint) {
                SurfaceControl.BUFFER_TRANSFORM_ROTATE_90 -> 90
                SurfaceControl.BUFFER_TRANSFORM_ROTATE_180 -> 180
                SurfaceControl.BUFFER_TRANSFORM_ROTATE_270 -> 270
                else -> 0
            }
        }
        return when (display?.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }

    internal companion object {
        private const val STEADY_MS = 300L
        private const val RETRY_MS = 2000L

        /** A clockwise turn, after which a picture of [width] x [height] fills the turned buffer. */
        fun turned(degrees: Int, width: Int, height: Int) = Matrix().apply {
            setRotate(degrees.toFloat())
            when (degrees) {
                90 -> postTranslate(height.toFloat(), 0f)
                180 -> postTranslate(width.toFloat(), height.toFloat())
                270 -> postTranslate(0f, width.toFloat())
            }
        }

        /** The buffer transform (ANATIVEWINDOW_TRANSFORM) that takes a clockwise turn back. */
        fun undo(degrees: Int) = when (degrees) { 90 -> 7; 180 -> 3; 270 -> 4; else -> 0 }
    }
}
