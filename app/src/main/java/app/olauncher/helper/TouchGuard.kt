package app.olauncher.helper

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.ActionMode
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.SearchEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.widget.AbsSeekBar
import app.olauncher.data.Prefs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot

/**
 * What counts as a touch, in every screen and dialog of the launcher (set in Settings > Touch):
 *  - a touch that begins on the very edge of the screen (the palm, the thumb holding the phone) is kept back until
 *    it moves: as a swipe it goes on, as a tap or a long press it is dropped;
 *  - a finger that slides away from where it came down, or stays down too long on something that has no long
 *    press, doesn't click what is under it;
 *  - the touches right after an app was opened or a screen came back are dropped (a second tap by mistake);
 *  - a tap on something that can be clicked gives a tick ([Haptics]).
 * It sits in front of each window's callback, so the screens themselves know nothing of it.
 */
object TouchGuard {
    const val SOFT = 0
    const val NORMAL = 1
    const val STRICT = 2

    private val EDGE_DP = intArrayOf(0, 5, 9)
    private val SLIDE_DP = intArrayOf(0, 14, 10)
    private val HOLD_MS = longArrayOf(0L, 900L, 650L)
    private val QUIET_MS = longArrayOf(0L, 250L, 400L)

    private var quietUntil = 0L

    fun level(context: Context) = Prefs(context).touchGuard.coerceIn(SOFT, STRICT)

    fun register(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {
                activity.window?.let { attach(it, activity) }
                quiet(activity)
            }

            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /** Puts the guard in front of [window] (an activity's, or a dialog's), once. */
    fun attach(window: Window, context: Context) {
        val callback = window.callback ?: return
        if (callback !is Guard) window.callback = Guard(context.applicationContext, window, callback)
    }

    /** Something was just opened: the touches of the next moment are not meant. */
    fun quiet(context: Context) {
        quietUntil = SystemClock.uptimeMillis() + QUIET_MS[level(context)]
    }

    private class Guard(private val context: Context, private val window: Window, private val base: Window.Callback) : Window.Callback by base {
        private val density = context.resources.displayMetrics.density
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        /** A touch that came down on the edge, not passed on yet. */
        private var held: MotionEvent? = null
        private var dropping = false
        private var downX = 0f
        private var downY = 0f
        private var far = false
        private var level = NORMAL

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            val action = ev.actionMasked
            if (action == MotionEvent.ACTION_DOWN) {
                level = level(context)
                held?.recycle()
                held = null
                dropping = false
                far = false
                downX = ev.x
                downY = ev.y
                Haptics.begin()
                if (SystemClock.uptimeMillis() < quietUntil) {
                    dropping = true
                    return true
                }
                val edge = EDGE_DP[level] * density
                val width = window.decorView.width
                if (edge > 0 && width > 0 && (ev.x < edge || ev.x > width - edge)) {
                    held = MotionEvent.obtain(ev)
                    return true
                }
                return base.dispatchTouchEvent(ev)
            }
            if (dropping) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) dropping = false
                return true
            }
            val moved = hypot(ev.x - downX, ev.y - downY)
            held?.let { first ->
                when {
                    action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL -> {
                        first.recycle()
                        held = null
                        return true
                    }
                    action == MotionEvent.ACTION_MOVE && moved <= slop -> return true
                    else -> {
                        // It moves (or a second finger came down): a gesture that was meant
                        held = null
                        base.dispatchTouchEvent(first)
                        first.recycle()
                    }
                }
            }
            val decor = window.peekDecorView()
            var tapped: View? = null
            if (decor != null) when (action) {
                MotionEvent.ACTION_MOVE -> {
                    val slide = SLIDE_DP[level] * density
                    if (!far && slide > 0 && moved > slide) {
                        far = true
                        unpress(decor, false)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val hold = HOLD_MS[level]
                    if (!far && hold > 0 && ev.eventTime - ev.downTime > hold) unpress(decor, true)
                    else if (!far && moved <= slop) tapped = clickableAt(decor, ev.x, ev.y)
                }
            }
            // Before the click: what it opens may take the view away
            tapped?.let { Haptics.tap(it) }
            return base.dispatchTouchEvent(ev)
        }

        /** Lets go of what is pressed, so that lifting the finger doesn't click it ([keepLong]: not what has a long press). */
        private fun unpress(view: View, keepLong: Boolean) {
            if (view.isPressed && view.hasOnClickListeners() && view !is AbsSeekBar && !(keepLong && view.isLongClickable)) view.isPressed = false
            if (view is ViewGroup) for (i in 0 until view.childCount) unpress(view.getChildAt(i), keepLong)
        }

        /** The deepest thing with a click under ([x], [y]), in [view]'s own coordinates. */
        private fun clickableAt(view: View, x: Float, y: Float): View? {
            if (view.visibility != View.VISIBLE || x < 0 || y < 0 || x > view.width || y > view.height) return null
            if (view is ViewGroup) for (i in view.childCount - 1 downTo 0) {
                val child = view.getChildAt(i)
                clickableAt(child, x + view.scrollX - child.left - child.translationX, y + view.scrollY - child.top - child.translationY)?.let { return it }
            }
            return if (view.hasOnClickListeners() && view.isEnabled) view else null
        }

        // Java's default methods are not passed on by "by base"
        override fun onSearchRequested(searchEvent: SearchEvent?): Boolean = base.onSearchRequested(searchEvent)
        override fun onWindowStartingActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? = base.onWindowStartingActionMode(callback, type)
        override fun onProvideKeyboardShortcuts(data: MutableList<android.view.KeyboardShortcutGroup>?, menu: android.view.Menu?, deviceId: Int) =
            base.onProvideKeyboardShortcuts(data, menu, deviceId)
    }
}

/**
 * The launcher's vibrations, one for each kind of gesture: a dry tick for a tap, a fuller one for something done,
 * a double one for something refused. Off from Settings > Touch; how strong they are is the phone's own setting.
 */
object Haptics {
    /** Something already ticked in this gesture (a rugged key goes down with its own tick). */
    private var ticked = false

    fun begin() {
        ticked = false
    }

    private fun perform(view: View, constant: Int) {
        if (!view.isAttachedToWindow || !Prefs(view.context).haptics) return
        ticked = true
        view.performHapticFeedback(constant)
    }

    /** A key going down. */
    fun key(view: View) = perform(view, HapticFeedbackConstants.KEYBOARD_TAP)

    /** A tap that did something, unless the gesture gave its tick already. */
    fun tap(view: View) {
        if (!ticked) perform(view, HapticFeedbackConstants.KEYBOARD_TAP)
    }

    /** A switch thrown, unless the tap on it ticked already. */
    fun toggle(view: View) {
        if (!ticked) perform(view, HapticFeedbackConstants.CONTEXT_CLICK)
    }

    fun confirm(view: View) = perform(view, if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)

    fun reject(view: View) = perform(view, if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS)
}

/** One way of moving for what follows the finger and comes back: a short spring that settles, and a plain ease. */
object Motion {
    const val SPRING_MS = 280L
    val spring = Interpolator { t -> (1.0 - exp(-7.0 * t) * cos(8.0 * t)).toFloat() }
    val ease: Interpolator = DecelerateInterpolator()
}
