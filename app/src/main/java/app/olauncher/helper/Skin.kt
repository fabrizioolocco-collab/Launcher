package app.olauncher.helper

import android.app.Activity
import android.app.Application
import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.drawable.toBitmap
import app.olauncher.R
import app.olauncher.data.Prefs
import java.io.File

/**
 * The launcher's looks (Settings > Appearance > Style), each always dark and with a wallpaper of its own:
 *  - MILITARY: olive and sand on a faint camouflage, panels with two cut corners, stencil clock,
 *    military date and countdowns in the calendar widget;
 *  - TACTICAL: the same shapes and texts on graphite and black, steel instead of sand;
 *  - ELEGANT: translucent rounded "glass" panels on a deep wallpaper with soft colours, thin clock.
 *  - RUGGED: a tool moulded in polymer, in the colour chosen ([Material]): keys that go down, dug-in
 *    fields, screwed plates and an instrument's display for the calendar (see [RuggedDrawable]).
 * NONE leaves the launcher as it is. The colours come from a theme overlay applied to every
 * activity; the shapes from [panel]; the wallpaper is set (and the previous one put back) by
 * [syncWallpaper].
 */
object Skin {

    enum class Kind(val id: String, val label: Int) {
        NONE("", R.string.ml_skin_none),
        MILITARY("military", R.string.ml_skin_military),
        TACTICAL("tactical", R.string.ml_skin_tactical),
        ELEGANT("elegant", R.string.ml_skin_elegant),
        RUGGED("rugged", R.string.ml_skin_rugged),
    }

    class Palette(
        val text: Int, val dim: Int, val accent: Int, val panel: Int, val panelStroke: Int,
        val ground: Int, val alert: Int,
        /** Multiplied over the home icons (white line icons take this colour); 0 = as they are. */
        val iconTint: Int,
    )

    private const val RUGGED_ACCENT = 0xFFFF8A35.toInt()

    /** The colours of the RUGGED look's polymer. */
    enum class Material(val id: String, val label: Int, val style: Int, val palette: Palette) {
        GREY("grey", R.string.ml_skin_grey, R.style.SkinRuggedGrey, Palette(
            text = 0xFFE6E9EA.toInt(), dim = 0xFFAEB6BA.toInt(), accent = RUGGED_ACCENT,
            panel = 0xFF363B3E.toInt(), panelStroke = 0xFF4A5054.toInt(), ground = 0xFF2B2F31.toInt(),
            alert = 0xFFFF7A6B.toInt(), iconTint = 0,
        )),
        OLIVE("olive", R.string.ml_skin_olive, R.style.SkinRuggedOlive, Palette(
            text = 0xFFEBE3BD.toInt(), dim = 0xFFBBB58E.toInt(), accent = RUGGED_ACCENT,
            panel = 0xFF3A4130.toInt(), panelStroke = 0xFF525A41.toInt(), ground = 0xFF2C3121.toInt(),
            alert = 0xFFFF7A6B.toInt(), iconTint = 0,
        )),
        COYOTE("coyote", R.string.ml_skin_coyote, R.style.SkinRuggedCoyote, Palette(
            text = 0xFFF6EBD3.toInt(), dim = 0xFFD6C8A9.toInt(), accent = RUGGED_ACCENT,
            panel = 0xFF574A35.toInt(), panelStroke = 0xFF73634A.toInt(), ground = 0xFF453A29.toInt(),
            alert = 0xFFFF7A6B.toInt(), iconTint = 0,
        )),
        BLACK("black", R.string.ml_skin_black, R.style.SkinRuggedBlack, Palette(
            text = 0xFFE3E7EA.toInt(), dim = 0xFF98A1A8.toInt(), accent = RUGGED_ACCENT,
            panel = 0xFF212427.toInt(), panelStroke = 0xFF373C40.toInt(), ground = 0xFF151719.toInt(),
            alert = 0xFFFF7A6B.toInt(), iconTint = 0,
        )),
        NAVY("navy", R.string.ml_skin_navy, R.style.SkinRuggedNavy, Palette(
            text = 0xFFE6EDF5.toInt(), dim = 0xFFA6B4C5.toInt(), accent = RUGGED_ACCENT,
            panel = 0xFF283547.toInt(), panelStroke = 0xFF3C4D63.toInt(), ground = 0xFF1C2634.toInt(),
            alert = 0xFFFF7A6B.toInt(), iconTint = 0,
        )),
        BRICK("brick", R.string.ml_skin_brick, R.style.SkinRuggedBrick, Palette(
            text = 0xFFF8E6E0.toInt(), dim = 0xFFDBB7AD.toInt(), accent = RUGGED_ACCENT,
            panel = 0xFF522C26.toInt(), panelStroke = 0xFF704037.toInt(), ground = 0xFF3F211C.toInt(),
            alert = 0xFFFF7A6B.toInt(), iconTint = 0,
        )),
    }

    /** The glass of the RUGGED look's displays: light with dark ink, or lit from behind (amber on black). */
    fun lcd(context: Context) = if (Prefs(context).skinLcdNight) 0xFF17130B.toInt() else 0xFFAEB898.toInt()

    /** The ink on [lcd]. */
    fun lcdInk(context: Context) = if (Prefs(context).skinLcdNight) 0xFFFFB347.toInt() else 0xFF161C12.toInt()

    /** A red that can be read on [lcd]. */
    fun lcdAlert(context: Context) = if (Prefs(context).skinLcdNight) 0xFFFF6A55.toInt() else 0xFF8E1B10.toInt()

    private val MILITARY = Palette(
        text = 0xFFD9D2AE.toInt(), dim = 0xFF8E8A6C.toInt(), accent = 0xFFC8AE6E.toInt(),
        panel = 0xFF1F2318.toInt(), panelStroke = 0xFF343A28.toInt(), ground = 0xFF121410.toInt(),
        alert = 0xFFFF7A1A.toInt(), iconTint = 0xFFC8AE6E.toInt(),
    )
    private val TACTICAL = Palette(
        text = 0xFFD5D8DA.toInt(), dim = 0xFF80868B.toInt(), accent = 0xFFB8BFC5.toInt(),
        panel = 0xFF15171A.toInt(), panelStroke = 0xFF2B2F33.toInt(), ground = 0xFF0A0B0C.toInt(),
        alert = 0xFFFF7A1A.toInt(), iconTint = 0,
    )
    private val ELEGANT = Palette(
        text = 0xFFFFFFFF.toInt(), dim = 0xFFB4B8CC.toInt(), accent = 0xFFE7C9A1.toInt(),
        panel = 0x1FFFFFFF, panelStroke = 0x38FFFFFF, ground = 0xFF15172B.toInt(),
        alert = 0xFFFFB0A6.toInt(), iconTint = 0,
    )

    fun kind(context: Context): Kind = Prefs(context).skin.let { id -> Kind.values().firstOrNull { it.id == id } ?: Kind.NONE }

    fun isOn(context: Context) = kind(context) != Kind.NONE

    /** Cut corners, stencil and condensed type. */
    fun cut(context: Context) = kind(context).let { it == Kind.MILITARY || it == Kind.TACTICAL || it == Kind.RUGGED }

    /** Capitals, military date and countdowns. */
    fun military(context: Context) = kind(context).let { it == Kind.MILITARY || it == Kind.TACTICAL }

    fun rugged(context: Context) = kind(context) == Kind.RUGGED

    /** RUGGED in full: with the screws and the calendar as a display. Light keeps only keys and wells. */
    fun ruggedFull(context: Context) = rugged(context) && !Prefs(context).skinLight

    fun material(context: Context): Material = Prefs(context).skinColor.let { id -> Material.values().firstOrNull { it.id == id } ?: Material.GREY }

    /** The look with its colour: what the wallpaper was made for. */
    private fun look(context: Context) = kind(context).let { if (it == Kind.RUGGED) it.id + ":" + material(context).id else it.id }

    fun palette(context: Context): Palette = kind(context).let { if (it == Kind.RUGGED) material(context).palette else palette(it) }

    private fun palette(kind: Kind) = when (kind) {
        Kind.TACTICAL -> TACTICAL
        Kind.ELEGANT -> ELEGANT
        else -> MILITARY
    }

    /** What is behind the launcher's own screens: the look's ground, in RUGGED with its grain. */
    fun ground(context: Context): Drawable =
        if (rugged(context)) RuggedDrawable.Ground(palette(context).ground) else android.graphics.drawable.ColorDrawable(palette(context).ground)

    /** [color] made readable on the display ([lcd]): darker on the light glass, lighter on the lit one, keeping its hue. */
    fun onLcd(context: Context, color: Int): Int {
        val glass = lcd(context)
        val toward = if (androidx.core.graphics.ColorUtils.calculateLuminance(glass) < 0.5) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        var c = color or 0xFF000000.toInt()
        var steps = 0
        while (androidx.core.graphics.ColorUtils.calculateContrast(c, glass) < 4.0 && steps++ < 30) {
            c = androidx.core.graphics.ColorUtils.blendARGB(c, toward, 0.12f)
        }
        return c
    }

    private fun overlay(context: Context) = when (kind(context)) {
        Kind.MILITARY -> R.style.SkinMilitary
        Kind.TACTICAL -> R.style.SkinTactical
        Kind.ELEGANT -> R.style.SkinElegant
        Kind.RUGGED -> material(context).style
        Kind.NONE -> 0
    }

    /** Every activity of the launcher (home, gallery, files, ToDo, viewers...) gets the look's colours. */
    fun register(app: Application) {
        if (isOn(app)) AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) = applyTo(activity)
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                // Before Android 10 there is no "pre created": this still runs before the content is set
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) applyTo(activity)
                solidWindow(activity)
            }
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /**
     * The launcher's own screens (gallery, files, ToDo...) get the look's ground as their window: the
     * theme shows the wallpaper, which then showed in the bands under the status bar and the navigation
     * bar in another colour. The home keeps the wallpaper; see-through screens stay as they are.
     */
    private fun solidWindow(activity: Activity) {
        if (!isOn(activity) || activity is app.olauncher.MainActivity) return
        val a = activity.theme.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent))
        val translucent = a.getBoolean(0, false)
        a.recycle()
        if (translucent) return
        val window = activity.window
        window.setBackgroundDrawable(ground(activity))
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        // The theme's "translucent bars" lay a grey veil over the status and navigation bars: off,
        // and the screen still drawn under them (its own padding keeps the content clear), so the
        // bars show the look's ground
        @Suppress("DEPRECATION")
        window.clearFlags(
            android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
                    android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION
        )
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        // Light icons on the dark ground
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    private fun applyTo(activity: Activity) {
        val style = overlay(activity)
        if (style != 0) activity.theme.applyStyle(style, true)
    }

    // ---------------------------------------------------------------- type

    private fun font(context: Context, res: Int): Typeface? = try {
        ResourcesCompat.getFont(context, res)
    } catch (e: Exception) {
        null
    }

    /** The clock's face: stencil on the cut looks, thin on the elegant one. */
    fun clockFace(context: Context): Typeface? = when (kind(context)) {
        Kind.MILITARY, Kind.TACTICAL, Kind.RUGGED -> font(context, R.font.ml_saira_stencil)
        Kind.ELEGANT -> Typeface.create("sans-serif-thin", Typeface.NORMAL)
        Kind.NONE -> null
    }

    /** The face of labels and lists: condensed on the cut looks. */
    fun bodyFace(context: Context): Typeface? = if (cut(context)) font(context, R.font.ml_saira_condensed) else null

    // ---------------------------------------------------------------- shapes

    /**
     * A panel in the look's shape: two cut corners ([cutDp]) or, on the elegant look, a rounded
     * ([radiusDp]) translucent sheet. [fill] / [stroke] default to the look's panel colours.
     * [role] and [screws] matter only to RUGGED, where a key, a field and a card differ.
     */
    fun panel(
        context: Context, fill: Int? = null, stroke: Int? = null, cutDp: Int = 10, radiusDp: Int = 20,
        role: RuggedDrawable.Role = RuggedDrawable.Role.PLATE, screws: Boolean = false,
    ): Drawable {
        val p = palette(context)
        if (rugged(context)) return RuggedDrawable(
            if ((role == RuggedDrawable.Role.SCREEN || role == RuggedDrawable.Role.GLASS) && !ruggedFull(context)) RuggedDrawable.Role.PLATE else role,
            when (role) {
                RuggedDrawable.Role.WELL -> RuggedDrawable.darker(p.ground, 0.5f)
                RuggedDrawable.Role.SCREEN, RuggedDrawable.Role.GLASS -> if (ruggedFull(context)) lcd(context) else fill ?: p.panel
                else -> fill ?: p.panel
            },
            // The looks' usual edges give way to light and shade; the others (notifications...) stay
            stroke?.takeIf { it != p.panelStroke } ?: 0,
            cutDp.dpToPx().toFloat(), screws && ruggedFull(context),
        )
        val f = fill ?: p.panel
        val s = stroke ?: p.panelStroke
        return if (cut(context)) NotchedDrawable(f, s, cutDp.dpToPx().toFloat())
        else GradientDrawable().apply {
            cornerRadius = radiusDp.dpToPx().toFloat()
            setColor(f)
            if (s ushr 24 > 0) setStroke(1.dpToPx(), s)
        }
    }

    private class NotchedDrawable(private val fill: Int, private val stroke: Int, private val cut: Float) : Drawable() {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = fill }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = stroke
            strokeWidth = 1.dpToPx().toFloat()
        }
        private val path = Path()

        override fun onBoundsChange(bounds: Rect) {
            super.onBoundsChange(bounds)
            val half = strokePaint.strokeWidth / 2
            val l = bounds.left + half
            val t = bounds.top + half
            val r = bounds.right - half
            val b = bounds.bottom - half
            val c = cut.coerceAtMost(minOf(r - l, b - t) / 3)
            path.reset()
            path.moveTo(l + c, t)
            path.lineTo(r, t)
            path.lineTo(r, b - c)
            path.lineTo(r - c, b)
            path.lineTo(l, b)
            path.lineTo(l, t + c)
            path.close()
        }

        override fun draw(canvas: Canvas) {
            if (fill ushr 24 > 0) canvas.drawPath(path, fillPaint)
            if (stroke ushr 24 > 0) canvas.drawPath(path, strokePaint)
        }

        override fun getOutline(outline: android.graphics.Outline) {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= 30) outline.setPath(path) else outline.setConvexPath(path)
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = (fill ushr 24) * alpha / 255
            strokePaint.alpha = (stroke ushr 24) * alpha / 255
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            strokePaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    // ---------------------------------------------------------------- wallpaper

    /** A soft blotch: centre (fractions of the size), radius (fraction of the width), colour. */
    private class Blotch(val cx: Float, val cy: Float, val r: Float, val color: Int)

    private fun blotches(kind: Kind) = when (kind) {
        // A faint olive camouflage
        Kind.MILITARY -> listOf(
            Blotch(0.2f, 0.25f, 0.55f, 0xFF1D2116.toInt()), Blotch(0.85f, 0.45f, 0.5f, 0xFF1A1D13.toInt()),
            Blotch(0.3f, 0.7f, 0.5f, 0xFF1C2015.toInt()), Blotch(0.75f, 0.9f, 0.45f, 0xFF191C12.toInt()),
        )
        // Graphite on black
        Kind.TACTICAL -> listOf(
            Blotch(0.15f, 0.2f, 0.6f, 0xFF15171A.toInt()), Blotch(0.9f, 0.5f, 0.55f, 0xFF121416.toInt()),
            Blotch(0.3f, 0.85f, 0.55f, 0xFF141618.toInt()),
        )
        // Warm, violet and teal lights on deep blue
        else -> listOf(
            Blotch(0.1f, 0.12f, 0.75f, 0xFFC96A4A.toInt()), Blotch(0.95f, 0.42f, 0.7f, 0xFF5A4FC4.toInt()),
            Blotch(0.25f, 0.92f, 0.85f, 0xFF1C7F8F.toInt()),
        )
    }

    private fun wallpaper(context: Context, kind: Kind): Bitmap {
        val metrics = context.resources.displayMetrics
        // Half the screen is plenty for soft gradients (and light on memory)
        val w = (minOf(metrics.widthPixels, metrics.heightPixels) / 2).coerceAtLeast(360)
        val h = (maxOf(metrics.widthPixels, metrics.heightPixels) / 2).coerceAtLeast(720)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (kind == Kind.RUGGED) {
            // Half size here: the grain at half scale comes out as in the screens
            RuggedDrawable.drawGround(canvas, w.toFloat(), h.toFloat(), palette(context).ground, 0.25f)
            return bitmap
        }
        canvas.drawColor(palette(kind).ground)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        blotches(kind).forEach { b ->
            val x = w * b.cx
            val y = h * b.cy
            val radius = w * b.r
            paint.shader = RadialGradient(x, y, radius, b.color, b.color and 0x00FFFFFF, Shader.TileMode.CLAMP)
            canvas.drawCircle(x, y, radius, paint)
        }
        return bitmap
    }

    private fun backupFile(context: Context) = File(context.filesDir, "wallpaper_before_skin.png")

    private fun setWallpaper(context: Context, bitmap: Bitmap) {
        val manager = WallpaperManager.getInstance(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            manager.setBitmap(bitmap, null, false, WallpaperManager.FLAG_SYSTEM)
            manager.setBitmap(bitmap, null, false, WallpaperManager.FLAG_LOCK)
        } else manager.setBitmap(bitmap)
    }

    /**
     * Makes the wallpaper match the look chosen (home and lock screen): the look's own wallpaper,
     * or, back on no look, the wallpaper there was before (when it could be saved) or the plain
     * one of the light / dark theme. Does nothing when it already matches. File work: call it off
     * the main thread.
     */
    @Synchronized
    fun syncWallpaper(context: Context) {
        val prefs = Prefs(context)
        val kind = kind(context)
        val look = look(context)
        if (prefs.skinWallpaper == look) return
        try {
            if (kind == Kind.NONE) {
                val backup = backupFile(context)
                val saved = if (backup.isFile) BitmapFactory.decodeFile(backup.absolutePath) else null
                if (saved != null) {
                    setWallpaper(context, saved)
                    saved.recycle()
                } else setPlainWallpaperByTheme(context, prefs.appTheme)
                backup.delete()
            } else {
                // Coming from no look: keep the wallpaper there is, to put it back later (needs the
                // storage permission; without it the plain wallpaper comes back instead)
                if (prefs.skinWallpaper.isEmpty()) try {
                    @Suppress("MissingPermission")
                    val current = WallpaperManager.getInstance(context).drawable
                    if (current != null) backupFile(context).outputStream().use {
                        current.toBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
                    }
                } catch (e: Throwable) {
                    backupFile(context).delete()
                }
                val bitmap = wallpaper(context, kind)
                setWallpaper(context, bitmap)
                bitmap.recycle()
            }
            prefs.skinWallpaper = look
        } catch (e: Throwable) {
            e.printStackTrace()
        }
    }
}
