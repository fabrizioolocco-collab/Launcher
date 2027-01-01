package app.olauncher.ui.widgets

import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import app.olauncher.helper.Haptics
import app.olauncher.helper.HomeLock
import app.olauncher.helper.Skin
import kotlin.math.abs
import kotlin.math.hypot

/** Callbacks of an item (widget or icon) placed on a [WidgetGridLayout]. */
interface GridItemListener {
    fun onLongPress(view: View)
    /** Finger moved by (dx, dy) since the touch began; [rawY] is the finger's screen position. */
    fun onDrag(view: View, dx: Float, dy: Float, rawY: Float)
    fun onDrop(view: View, dx: Float, dy: Float)
    /** Long press released without dragging. */
    fun onMenu(view: View)
}

/**
 * Nova-style touch handling shared by widgets and icons: a long press anywhere on the item (even
 * over clickable children) takes over the gesture; moving then drags the item, lifting without
 * moving opens its menu. [onTap] (icons) is called for a plain tap. While the home is locked
 * ([HomeLock]) the long press only opens the menu: the item doesn't move.
 */
class GridItemTouch(private val view: View, private val onTap: (() -> Unit)? = null) {

    var listener: GridItemListener? = null
    /**
     * Asked at the long press, with where on the screen the finger is: true when something inside
     * the item takes it for itself (e.g. the calendar's week starts a new event there); the item
     * then neither moves nor opens its menu, and the gesture goes on to its children.
     */
    var claim: ((Float, Float) -> Boolean)? = null

    private val touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
    private var downRawX = 0f
    private var downRawY = 0f
    /** Where the last gesture began on the screen (e.g. what a long press was on). */
    val downX get() = downRawX
    val downY get() = downRawY
    private var moved = false
    /** True from the long press until the finger is lifted: the gesture belongs to move / menu. */
    var longPressed = false
        private set
    private var dragging = false
    /** The long press happened with the home locked: menu only, no drag. */
    private var locked = false

    private val longPressRunnable = Runnable {
        if (view.parent != null && view.hasWindowFocus()) {
            if (claim?.invoke(downRawX, downRawY) == true) {
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                return@Runnable
            }
            longPressed = true
            if (onTap != null) lift()
            dragging = false
            locked = HomeLock.isOn(view.context)
            view.parent?.requestDisallowInterceptTouchEvent(true)
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (!locked) listener?.onLongPress(view)
        }
    }

    /** The key under an icon goes down with the finger (not when it only starts a swipe). */
    private val press = Runnable {
        view.isPressed = true
        shrink(true)
    }
    private val release = Runnable {
        view.isPressed = false
        shrink(false)
    }
    /** Rugged icons are keys that go down; the others give way a little under the finger. */
    private val rugged = Skin.rugged(view.context)

    private fun shrink(on: Boolean) {
        if (rugged) return
        val to = if (on) 0.94f else 1f
        if (view.scaleX != to) view.animate().scaleX(to).scaleY(to).setDuration(if (on) 50L else 120L).start()
    }

    private fun showPress(ev: MotionEvent) {
        if (onTap == null) return
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.removeCallbacks(release)
                // At once, or nearly: only a swipe that starts here gets away without it
                view.postDelayed(press, PRESS_MS)
            }
            MotionEvent.ACTION_MOVE -> if (moved) lift()
            MotionEvent.ACTION_UP -> if (moved) lift() else {
                // A quick tap: down and up again
                view.removeCallbacks(press)
                view.isPressed = true
                shrink(true)
                view.postDelayed(release, ViewConfiguration.getPressedStateDuration().toLong())
            }
            MotionEvent.ACTION_CANCEL -> lift()
        }
    }

    private fun lift() {
        view.removeCallbacks(press)
        view.isPressed = false
        shrink(false)
    }

    private fun track(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                moved = false
                view.removeCallbacks(longPressRunnable)
                view.postDelayed(longPressRunnable, longPressTimeout)
            }

            MotionEvent.ACTION_MOVE ->
                if (abs(ev.rawX - downRawX) > touchSlop || abs(ev.rawY - downRawY) > touchSlop) {
                    moved = true
                    view.removeCallbacks(longPressRunnable)
                }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.removeCallbacks(longPressRunnable)
        }
        showPress(ev)
    }

    /** From onInterceptTouchEvent: true once the long press took over. */
    fun intercept(ev: MotionEvent): Boolean {
        if (longPressed) return true
        track(ev)
        return false
    }

    /** From onTouchEvent. */
    fun touch(event: MotionEvent): Boolean {
        if (!longPressed) {
            track(event)
            if (event.actionMasked == MotionEvent.ACTION_UP && !moved && onTap != null) {
                Haptics.tap(view)
                onTap.invoke()
            }
            return true
        }
        val dx = event.rawX - downRawX
        val dy = event.rawY - downRawY
        if (locked) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (!dragging && hypot(dx, dy) > touchSlop) {
                    // Tried to move it: say why it stays put
                    dragging = true
                    Haptics.reject(view)
                    HomeLock.showLockedToast(view.context)
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging && event.actionMasked == MotionEvent.ACTION_UP) listener?.onMenu(view)
                    longPressed = false
                    dragging = false
                    locked = false
                }
            }
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && hypot(dx, dy) > touchSlop) dragging = true
                if (dragging) listener?.onDrag(view, dx, dy, event.rawY)
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) listener?.onDrop(view, dx, dy)
                else if (event.actionMasked == MotionEvent.ACTION_UP) listener?.onMenu(view)
                else listener?.onDrop(view, 0f, 0f)
                longPressed = false
                dragging = false
            }
        }
        return true
    }

    private companion object {
        const val PRESS_MS = 40L
    }

    fun cancel() {
        view.removeCallbacks(longPressRunnable)
        if (onTap != null) lift()
    }
}
