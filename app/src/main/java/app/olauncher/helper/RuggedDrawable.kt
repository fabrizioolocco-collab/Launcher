package app.olauncher.helper

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import androidx.core.graphics.ColorUtils
import java.util.Random

/**
 * The pieces of the "Rugged" look (see [Skin]), moulded in one polymer:
 *  - KEY sticks out and can be pressed: it goes down under the finger with a dry tick;
 *  - WELL is dug in: where one writes, and the tray of the dock;
 *  - PLATE is a flat sheet with a bevelled edge: cards, lists, dialogs ([screws] in its corners);
 *  - SCREEN is an instrument's display under glass, in a screwed frame (its ink: [Skin.lcdInk]);
 *  - GLASS is the same display without the frame, let into a plate: the pieces of the calendar widget.
 * What sticks out must always be something to press.
 */
class RuggedDrawable(
    private val role: Role,
    private val fill: Int,
    /** A colour of its own for the edge (e.g. an app with notifications); 0 = only light and shade. */
    private val edge: Int,
    private val cut: Float,
    private val screws: Boolean = false,
    /** Room left empty around the piece, inside the view: the view takes touches there too (keys close to each other). */
    private val padX: Float = 0f,
    private val padY: Float = 0f,
) : Drawable() {

    enum class Role { KEY, WELL, PLATE, SCREEN, GLASS }

    private val dp = 1.dpToPx().coerceAtLeast(1).toFloat()
    private val face = Path()
    private val area = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val grain = grainPaint()
    private var body: Shader? = null
    private var bevel: Shader? = null
    private var shade: Shader? = null
    private var depth = 0f
    private var pressed = false
    private var fade = 255

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        depth = if (role != Role.KEY) 0f else if (bounds.height() < 40 * dp) 2 * dp else 3 * dp
        area.set(bounds)
        area.inset(dp / 2 + padX, dp / 2 + padY)
        area.bottom -= depth
        outlinePath(face, area, cut)
        val top = area.top
        val bottom = area.bottom
        body = when {
            fill ushr 24 == 0 -> null
            role == Role.KEY -> LinearGradient(0f, top, 0f, bottom, lighter(fill, 0.13f), darker(fill, 0.2f), Shader.TileMode.CLAMP)
            else -> null
        }
        bevel = when (role) {
            Role.KEY -> LinearGradient(0f, top, 0f, bottom, intArrayOf(0x66FFFFFF, 0x18FFFFFF, 0x66000000), floatArrayOf(0f, 0.3f, 1f), Shader.TileMode.CLAMP)
            Role.PLATE -> LinearGradient(0f, top, 0f, bottom, 0x3DFFFFFF, 0x70000000, Shader.TileMode.CLAMP)
            // Dug in: the light catches the lower edge
            else -> LinearGradient(0f, top, 0f, bottom, 0xB0000000.toInt(), 0x3DFFFFFF, Shader.TileMode.CLAMP)
        }
        shade = if (role == Role.WELL) LinearGradient(0f, top, 0f, top + 8 * dp, 0x99000000.toInt(), 0, Shader.TileMode.CLAMP)
        else if (role == Role.GLASS) LinearGradient(0f, top, 0f, top + 7 * dp, 0x70000000, 0, Shader.TileMode.CLAMP)
        else if (role == Role.SCREEN) LinearGradient(0f, top + BEZEL * dp, 0f, top + (BEZEL + 9) * dp, 0x80000000.toInt(), 0, Shader.TileMode.CLAMP)
        else null
    }

    override fun draw(canvas: Canvas) {
        if (area.width() <= 0 || area.height() <= 0) return
        val layer = if (fade < 255) canvas.saveLayerAlpha(RectF(bounds), fade) else -1
        when (role) {
            Role.KEY -> drawKey(canvas)
            Role.SCREEN -> drawScreen(canvas)
            else -> drawSheet(canvas)
        }
        if (layer >= 0) canvas.restoreToCount(layer)
        settle()
    }

    private fun drawKey(canvas: Canvas) {
        canvas.save()
        canvas.translate(0f, depth)
        paint.shader = null
        // The key's side, or the slot it went down into
        paint.color = darker(solid(fill), 0.68f)
        canvas.drawPath(face, paint)
        canvas.restore()
        canvas.save()
        if (pressed) canvas.translate(0f, depth)
        paint.color = Color.BLACK
        paint.shader = body
        if (body != null) canvas.drawPath(face, paint)
        paint.shader = null
        canvas.drawPath(face, grain)
        if (pressed) {
            paint.color = 0x38000000
            canvas.drawPath(face, paint)
        }
        rim(canvas, dp)
        canvas.restore()
    }

    private fun drawSheet(canvas: Canvas) {
        paint.shader = null
        if (fill ushr 24 > 0) {
            paint.color = fill
            canvas.drawPath(face, paint)
            // On a see-through fill the grain of what is behind is enough
            if (role == Role.PLATE && fill ushr 24 > 0x80) canvas.drawPath(face, grain)
        }
        shade?.let {
            paint.color = Color.BLACK
            paint.shader = it
            canvas.drawPath(face, paint)
            paint.shader = null
        }
        rim(canvas, dp)
        if (screws && area.width() > 80 * dp && area.height() > 60 * dp) screwsAt(canvas, 11 * dp, 3.5f * dp)
    }

    private fun rim(canvas: Canvas, width: Float) {
        line.strokeWidth = width
        if (edge ushr 24 > 0) {
            line.shader = null
            line.color = edge
        } else {
            line.color = Color.BLACK
            line.shader = bevel
        }
        canvas.drawPath(face, line)
    }

    private fun drawScreen(canvas: Canvas) {
        val r = 10 * dp
        paint.shader = null
        paint.color = 0xFF0C0D0E.toInt()
        canvas.drawRoundRect(area, r, r, paint)
        canvas.drawRoundRect(area, r, r, grain)
        line.strokeWidth = dp
        line.color = Color.BLACK
        line.shader = bevel
        canvas.drawRoundRect(area, r, r, line)
        val glass = RectF(area).apply { inset(BEZEL * dp, BEZEL * dp) }
        if (glass.width() <= 0 || glass.height() <= 0) return
        val g = 4 * dp
        paint.color = Color.BLACK
        paint.shader = LinearGradient(glass.left, glass.top, glass.right, glass.bottom, lighter(fill, 0.16f), fill, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(glass, g, g, paint)
        paint.shader = shade
        canvas.drawRoundRect(glass, g, g, paint)
        paint.shader = null
        screwsAt(canvas, 5.5f * dp, 2.5f * dp)
    }

    private fun screwsAt(canvas: Canvas, inset: Float, r: Float) {
        screw(canvas, area.left + inset, area.top + inset, r, 35f)
        screw(canvas, area.right - inset, area.top + inset, r, 110f)
        screw(canvas, area.left + inset, area.bottom - inset, r, 160f)
        screw(canvas, area.right - inset, area.bottom - inset, r, 70f)
    }

    private fun screw(canvas: Canvas, x: Float, y: Float, r: Float, angle: Float) {
        paint.shader = null
        paint.color = 0x90000000.toInt()
        canvas.drawCircle(x, y, r + dp, paint)
        paint.color = Color.BLACK
        paint.shader = RadialGradient(x - r * 0.4f, y - r * 0.4f, r * 1.6f, 0xFFB9C0C6.toInt(), 0xFF50575D.toInt(), Shader.TileMode.CLAMP)
        canvas.drawCircle(x, y, r, paint)
        paint.shader = null
        canvas.save()
        canvas.rotate(angle, x, y)
        paint.color = 0xD0000000.toInt()
        canvas.drawRect(x - r, y - r * 0.18f, x + r, y + r * 0.18f, paint)
        canvas.restore()
    }

    // ---------------------------------------------------------------- pressing

    override fun isStateful() = role == Role.KEY

    override fun onStateChange(state: IntArray): Boolean {
        if (role != Role.KEY) return false
        val now = state.contains(android.R.attr.state_pressed)
        if (now == pressed) return false
        pressed = now
        val view = callback as? View
        // The phone's own "touch vibration" setting decides whether it is felt
        if (now && view != null) Haptics.key(view)
        settle()
        invalidateSelf()
        return true
    }

    /** What is on the key goes down with it: scrolled, so the view itself stays where it is. */
    private fun settle() {
        if (role != Role.KEY) return
        val view = callback as? View ?: return
        val to = (if (pressed) -depth / 2 else depth / 2).toInt()
        if (view.scrollY != to) view.post { if (view.background === this) view.scrollY = to }
    }

    // ---------------------------------------------------------------- the rest

    override fun getOutline(outline: Outline) {
        if (role == Role.SCREEN) return outline.setRoundRect(bounds, 10 * dp)
        if (face.isEmpty) return
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= 30) outline.setPath(face) else outline.setConvexPath(face)
    }

    override fun setAlpha(alpha: Int) {
        fade = alpha
        invalidateSelf()
    }

    override fun getAlpha() = fade

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        /** The frame of a SCREEN, in dp: its content needs at least this much padding, and some more. */
        const val BEZEL = 8

        fun lighter(color: Int, by: Float) = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(color, Color.WHITE, by), Color.alpha(color))
        fun darker(color: Int, by: Float) = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(color, Color.BLACK, by), Color.alpha(color))
        private fun solid(color: Int) = color or 0xFF000000.toInt()

        /** A rectangle with the top left and the bottom right corner cut. */
        private fun outlinePath(path: Path, a: RectF, cut: Float) {
            val c = cut.coerceAtMost(minOf(a.width(), a.height()) / 3).coerceAtLeast(0f)
            path.reset()
            path.moveTo(a.left + c, a.top)
            path.lineTo(a.right, a.top)
            path.lineTo(a.right, a.bottom - c)
            path.lineTo(a.right - c, a.bottom)
            path.lineTo(a.left, a.bottom)
            path.lineTo(a.left, a.top + c)
            path.close()
        }

        /** The polymer's fine grain, the same tile everywhere. */
        private val tile: Bitmap by lazy {
            val size = 128
            val random = Random(7)
            val pixels = IntArray(size * size) {
                val n = random.nextGaussian()
                val alpha = (kotlin.math.abs(n) * 13).toInt().coerceAtMost(44)
                (alpha shl 24) or if (n > 0) 0xFFFFFF else 0
            }
            Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
        }

        fun grainPaint(scale: Float = 0.5f) = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
                val s = (scale * 1.dpToPx()).coerceAtLeast(1f)
                setLocalMatrix(Matrix().apply { setScale(s, s) })
            }
        }

        /** The light from above on a whole screen [h] high. */
        private fun lightPaint(h: Float) = Paint(Paint.DITHER_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(0x1FFFFFFF, 0x00FFFFFF, 0x00000000, 0x4D000000),
                floatArrayOf(0f, 0.45f, 0.5f, 1f), Shader.TileMode.CLAMP)
        }

        /** A whole screen of polymer, lit from above. [grainScale] as in [grainPaint]. */
        fun drawGround(canvas: Canvas, w: Float, h: Float, color: Int, grainScale: Float) {
            canvas.drawColor(color)
            canvas.drawRect(0f, 0f, w, h, lightPaint(h))
            canvas.drawRect(0f, 0f, w, h, grainPaint(grainScale))
        }
    }

    /** The same ground as the window of the launcher's own screens. */
    class Ground(color: Int) : Drawable() {
        private val base = Paint().apply { this.color = color }
        private val grain = grainPaint()
        private var light = Paint()

        override fun onBoundsChange(bounds: Rect) {
            super.onBoundsChange(bounds)
            light = lightPaint(bounds.height().coerceAtLeast(1).toFloat())
        }

        override fun draw(canvas: Canvas) {
            canvas.drawRect(bounds, base)
            canvas.drawRect(bounds, light)
            canvas.drawRect(bounds, grain)
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.OPAQUE
    }
}
