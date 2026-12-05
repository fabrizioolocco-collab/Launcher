package app.olauncher.ui.widgets

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.ScrollView
import androidx.core.graphics.ColorUtils
import app.olauncher.helper.CalendarEvents
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The calendar widget's week: seven columns, Monday to Sunday, with the timed events and todos as
 * colored blocks at their hours, the all-day ones (and the todos without a time) in a band on top,
 * and a red line for now. The text in a block shrinks as far as needed to fit whole; pinch to
 * stretch the hours (zoom) when it gets too small. A tap on a block opens it, elsewhere in a
 * column (or on its day) shows that day.
 */
@SuppressLint("ViewConstructor")
class WeekGridView(context: Context) : View(context) {

    /** Something in the week: [startMin] / [endMin] are minutes from the day's midnight (ignored when [allDay]). */
    class Item(
        val day: Int,
        val startMin: Int,
        val endMin: Int,
        val allDay: Boolean,
        val title: String,
        val color: Int,
        val dim: Boolean,
        val onTap: () -> Unit,
    )

    var weekStart = 0
        set(value) {
            // Another week: the event being placed is gone with the one it was on
            if (field != value) draft = null
            field = value
        }
    var items: List<Item> = emptyList()
    var zoom = 1f
    /** Hours chosen in the settings (from, to); -1: 8-20, widened to whatever the week has. */
    var fixedFirst = -1
    var fixedLast = -1
    var textColor = Color.WHITE
    var typeface: Typeface = Typeface.DEFAULT
    /** Largest text size of the blocks, in sp (they shrink from here to fit). */
    var maxTextSp = 10f
    var onDayTap: (Int) -> Unit = {}
    /** Called at the end of a pinch with the new zoom (to keep it). */
    var onZoomed: (Float) -> Unit = {}

    /**
     * A new event being placed, like on the iPhone's week: born from a long press ([beginDraft]),
     * dragged to move it (also to another day), by its top or bottom edge to change when it starts
     * or ends, tapped to confirm ([onDraftConfirm]: day, start and end minute), dropped by a tap elsewhere.
     */
    class Draft(var day: Int, var startMin: Int, var endMin: Int)

    var draft: Draft? = null
        private set
    var draftColor = 0xFF3D8BFF.toInt()
    var onDraftConfirm: (Int, Int, Int) -> Unit = { _, _, _ -> }
    /** True while a finger is moving the draft: the gesture is not a swipe or a scroll. */
    var draftDragging = false
        private set

    fun clearDraft() {
        if (draft == null) return
        draft = null
        draftMode = DRAFT_NONE
        draftDragging = false
        invalidate()
    }

    private val density = resources.displayMetrics.density
    private val scaled = resources.displayMetrics.scaledDensity
    private fun dp(v: Float) = v * density

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    // Layout, worked out in onMeasure
    private val gutter get() = dp(GUTTER_DP.toFloat())
    private val headerH get() = dp(34f)
    private var bandH = 0f
    private var firstHour = 8
    private var lastHour = 20
    /** Height of an hour: at zoom 1 the whole grid fills the room it is given ([fitHeight]), whatever the hours shown. */
    private var hourH = 0f
    /** Room the grid has to fill (the height of the list it sits in); 0: unknown, the hours get their base height. */
    var fitHeight = 0
        set(value) {
            if (field == value) return
            field = value
            refresh()
        }
    private var colW = 0f
    private val gap get() = dp(2f)

    /** Drawn blocks with their place, for taps. */
    private val placed = mutableListOf<Pair<RectF, Item>>()
    /** All-day band: per item its rect and text layout. */
    private val bandLayouts = mutableListOf<Triple<RectF, Item, StaticLayout>>()
    /** Timed items: rect and the layout that fits. */
    private val blockLayouts = mutableListOf<Triple<RectF, Item, StaticLayout>>()

    private val now get() = System.currentTimeMillis()

    fun refresh() {
        requestLayout()
        invalidate()
    }

    // ---------------------------------------------------------------- layout

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        colW = ((w - gutter) / 7f).coerceAtLeast(1f)
        // Hours: 8-20, widened to whatever the week has
        val timed = items.filter { !it.allDay }
        if (fixedFirst in 0..23 && fixedLast > fixedFirst) {
            firstHour = fixedFirst
            lastHour = fixedLast.coerceAtMost(24)
        } else {
            firstHour = min(DEFAULT_FIRST, timed.minOfOrNull { floor(it.startMin / 60f).toInt() } ?: DEFAULT_FIRST).coerceIn(0, 23)
            lastHour = max(DEFAULT_LAST, timed.maxOfOrNull { ceil(it.endMin / 60f).toInt() } ?: DEFAULT_LAST).coerceIn(firstHour + 1, 24)
        }
        layoutBand()
        // Always as tall as its room: fewer hours (or no weather row above) make the hours taller,
        // the player below makes them shorter; a pinch stretches them from there
        val free = fitHeight - headerH - bandH - dp(6f)
        val base = if (fitHeight > 0) (free / (lastHour - firstHour)).coerceAtLeast(dp(MIN_HOUR_DP)) else dp(BASE_HOUR_DP)
        hourH = base * zoom
        layoutBlocks()
        val h = headerH + bandH + (lastHour - firstHour) * hourH + dp(6f)
        setMeasuredDimension(w, h.toInt())
    }

    private fun colLeft(i: Int) = gutter + i * colW

    private fun fitLayout(title: String, width: Int, maxHeight: Float, color: Int): StaticLayout {
        text.typeface = typeface
        text.color = contrast(color)
        var sp = maxTextSp
        var layout = build(title, width, sp)
        while (layout.height > maxHeight && sp > MIN_TEXT_SP) {
            sp = max(MIN_TEXT_SP, sp - 0.5f)
            layout = build(title, width, sp)
        }
        return layout
    }

    /** Each layout gets its own paint: the layout keeps it and draws with it later. */
    private fun build(title: String, width: Int, sp: Float): StaticLayout {
        val paint = TextPaint(text).apply { textSize = sp * scaled }
        return StaticLayout.Builder.obtain(title, 0, title.length, paint, width.coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(0f, 0.95f)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()
    }

    /** The all-day items stacked in each column; the band is as tall as the fullest column. */
    private fun layoutBand() {
        bandLayouts.clear()
        val pad = dp(2f)
        var tallest = 0f
        for (i in 0 until 7) {
            var y = 0f
            items.filter { it.allDay && it.day == weekStart + i }.forEach { item ->
                val inner = (colW - gap - pad * 2).toInt()
                // Up to three lines in the band, smaller text before cutting
                val layout = fitLayout(item.title, inner, maxTextSp * scaled * 3.2f, item.color)
                val h = layout.height + pad * 2
                bandLayouts += Triple(RectF(colLeft(i), y, colLeft(i) + colW - gap, y + h), item, layout)
                y += h + gap
            }
            tallest = max(tallest, y)
        }
        bandH = if (tallest > 0) tallest + dp(4f) else 0f
    }

    /** Timed items as blocks; side by side where they overlap. */
    private fun layoutBlocks() {
        blockLayouts.clear()
        val pad = dp(2f)
        val minH = dp(14f)
        for (i in 0 until 7) {
            val day = items.filter { !it.allDay && it.day == weekStart + i }.sortedWith(compareBy({ it.startMin }, { -it.endMin }))
            // Clusters of overlapping items, each split in lanes
            var cluster = mutableListOf<Item>()
            var clusterEnd = -1
            fun flush() {
                if (cluster.isEmpty()) return
                val laneEnds = mutableListOf<Int>()
                val lanes = cluster.map { item ->
                    val shownEnd = max(item.endMin, item.startMin + (minH / hourH * 60).toInt())
                    var lane = laneEnds.indexOfFirst { it <= item.startMin }
                    if (lane < 0) {
                        laneEnds += shownEnd
                        lane = laneEnds.size - 1
                    } else laneEnds[lane] = shownEnd
                    item to lane
                }
                val laneW = (colW - gap) / laneEnds.size
                lanes.forEach { (item, lane) ->
                    val top = minuteY(item.startMin)
                    val bottom = max(minuteY(item.endMin), top + minH)
                    val left = colLeft(i) + lane * laneW
                    val r = RectF(left, top, left + laneW - (if (lane < laneEnds.size - 1) gap else 0f), bottom - dp(1f))
                    val layout = fitLayout(item.title, (r.width() - pad * 2).toInt(), r.height() - pad * 2, item.color)
                    blockLayouts += Triple(r, item, layout)
                }
                cluster = mutableListOf()
                clusterEnd = -1
            }
            day.forEach { item ->
                val shownEnd = max(item.endMin, item.startMin + (minH / hourH * 60).toInt())
                if (cluster.isNotEmpty() && item.startMin >= clusterEnd) flush()
                cluster += item
                clusterEnd = max(clusterEnd, shownEnd)
            }
            flush()
        }
    }

    private fun draftRect(d: Draft): RectF {
        val i = (d.day - weekStart).coerceIn(0, 6)
        return RectF(colLeft(i), minuteY(d.startMin), colLeft(i) + colW - gap, minuteY(d.endMin))
    }

    /** The minute of the day at [y], on the quarter of an hour. */
    private fun minuteAt(y: Float): Int {
        val minute = firstHour * 60 + ((y - headerH - bandH) / hourH * 60f)
        return (Math.round(minute / SNAP) * SNAP).coerceIn(firstHour * 60, lastHour * 60)
    }

    private fun minuteY(minute: Int) = headerH + bandH + (minute.coerceIn(firstHour * 60, lastHour * 60) - firstHour * 60) / 60f * hourH

    /** Dark text on light colors, white on dark ones. */
    private fun contrast(color: Int) = if (ColorUtils.calculateLuminance(color or 0xFF000000.toInt()) > 0.45) 0xFF10141C.toInt() else Color.WHITE

    // ---------------------------------------------------------------- drawing

    override fun onDraw(canvas: Canvas) {
        placed.clear()
        val today = CalendarEvents.julianDay(now)
        val gridTop = headerH + bandH
        val gridBottom = gridTop + (lastHour - firstHour) * hourH

        // Column grounds, today's tinted
        for (i in 0 until 7) {
            fill.color = ColorUtils.setAlphaComponent(textColor, if (weekStart + i == today) 0x22 else 0x0C)
            rect.set(colLeft(i), gridTop, colLeft(i) + colW - gap, gridBottom)
            canvas.drawRoundRect(rect, dp(5f), dp(5f), fill)
        }
        // Hour lines and labels
        text.typeface = typeface
        text.textSize = 9f * scaled
        text.color = ColorUtils.setAlphaComponent(textColor, 0x8C)
        text.textAlign = Paint.Align.RIGHT
        fill.color = ColorUtils.setAlphaComponent(textColor, 0x16)
        val step = if (hourH < dp(16f)) 2 else 1
        for (h in firstHour..lastHour) {
            val y = gridTop + (h - firstHour) * hourH
            if (h in (firstHour + 1) until lastHour) canvas.drawRect(gutter, y, colLeft(7) - gap, y + max(1f, dp(0.5f)), fill)
            if ((h - firstHour) % step == 0 && h < lastHour) canvas.drawText(h.toString(), gutter - dp(4f), y + text.textSize * 0.8f, text)
        }
        text.textAlign = Paint.Align.LEFT

        // Day headers: initial and number, today's number in a circle
        val initial = SimpleDateFormat("EEEEE", Locale.getDefault())
        for (i in 0 until 7) {
            val day = weekStart + i
            val cx = colLeft(i) + (colW - gap) / 2
            text.textAlign = Paint.Align.CENTER
            text.textSize = 10f * scaled
            text.typeface = Typeface.create(typeface, Typeface.BOLD)
            text.color = ColorUtils.setAlphaComponent(textColor, 0xA0)
            canvas.drawText(initial.format(Date(CalendarEvents.dayStart(day) + 12 * 3_600_000L)).uppercase(Locale.getDefault()), cx, dp(10f), text)
            text.textSize = 14f * scaled
            val number = SimpleDateFormat("d", Locale.getDefault()).format(Date(CalendarEvents.dayStart(day) + 12 * 3_600_000L))
            if (day == today) {
                fill.color = textColor
                canvas.drawCircle(cx, dp(23f), dp(10f), fill)
                text.color = contrast(textColor)
            } else text.color = textColor
            canvas.drawText(number, cx, dp(23f) + text.textSize * 0.36f, text)
        }
        text.textAlign = Paint.Align.LEFT
        text.typeface = typeface

        // All-day band and blocks
        val pad = dp(2f)
        bandLayouts.forEach { (r0, item, layout) ->
            val r = RectF(r0).apply { offset(0f, headerH) }
            drawBlock(canvas, r, item, layout, pad)
        }
        blockLayouts.forEach { (r, item, layout) -> drawBlock(canvas, r, item, layout, pad) }

        draft?.takeIf { it.day - weekStart in 0..6 }?.let { drawDraft(canvas, it) }

        // Now
        val todayIndex = today - weekStart
        if (todayIndex in 0..6) {
            val minute = ((now - CalendarEvents.dayStart(today)) / 60_000L).toInt()
            if (minute in firstHour * 60..lastHour * 60) {
                val y = minuteY(minute)
                fill.color = NOW_COLOR
                canvas.drawRect(colLeft(todayIndex) - dp(1f), y - dp(1f), colLeft(todayIndex) + colW - gap + dp(1f), y + dp(1f), fill)
                canvas.drawCircle(colLeft(todayIndex), y, dp(3f), fill)
            }
        }
    }

    private fun drawBlock(canvas: Canvas, r: RectF, item: Item, layout: StaticLayout, pad: Float) {
        placed += r to item
        val alpha = if (item.dim) 0x66 else 0xEE
        fill.color = ColorUtils.setAlphaComponent(item.color or 0xFF000000.toInt(), alpha)
        canvas.drawRoundRect(r, dp(4f), dp(4f), fill)
        canvas.save()
        canvas.clipRect(r.left + pad, r.top + pad, r.right - pad, r.bottom - pad)
        canvas.translate(r.left + pad, r.top + pad)
        layout.paint.color = contrast(item.color)
        layout.paint.alpha = if (item.dim) 0xB0 else 0xFF
        layout.draw(canvas)
        canvas.restore()
    }

    private fun clock(minute: Int) = String.format(Locale.getDefault(), "%d:%02d", minute / 60, minute % 60)

    /** The draft: a tinted block with its border, a knob on each edge and its times. */
    private fun drawDraft(canvas: Canvas, d: Draft) {
        val r = draftRect(d)
        val color = draftColor or 0xFF000000.toInt()
        fill.style = Paint.Style.FILL
        fill.color = ColorUtils.setAlphaComponent(color, 0x99)
        canvas.drawRoundRect(r, dp(4f), dp(4f), fill)
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = dp(1.5f)
        fill.color = color
        canvas.drawRoundRect(r, dp(4f), dp(4f), fill)
        fill.style = Paint.Style.FILL
        // Knobs: top on the left, bottom on the right
        val knob = dp(4.5f)
        listOf(r.left + dp(7f) to r.top, r.right - dp(7f) to r.bottom).forEach { (x, y) ->
            fill.color = Color.WHITE
            canvas.drawCircle(x, y, knob, fill)
            fill.style = Paint.Style.STROKE
            fill.color = color
            canvas.drawCircle(x, y, knob, fill)
            fill.style = Paint.Style.FILL
        }
        // Start and end, in the block when there's room, else just the start
        text.typeface = Typeface.create(typeface, Typeface.BOLD)
        text.textSize = 9f * scaled
        text.color = contrast(color)
        text.textAlign = Paint.Align.CENTER
        val cx = r.centerX()
        if (r.height() > text.textSize * 2.6f) {
            canvas.drawText(clock(d.startMin), cx, r.centerY() - dp(1f), text)
            canvas.drawText(clock(d.endMin), cx, r.centerY() + text.textSize, text)
        } else if (r.height() > text.textSize * 1.2f) canvas.drawText(clock(d.startMin), cx, r.centerY() + text.textSize * 0.36f, text)
        text.textAlign = Paint.Align.LEFT
        text.typeface = typeface
    }

    // ---------------------------------------------------------------- touch

    private var pinching = false

    private var draftMode = DRAFT_NONE
    private var draftDownX = 0f
    private var draftDownY = 0f
    /** The draft when the finger came down on it. */
    private var draftFromStart = 0
    private var draftFromEnd = 0
    /** This gesture began with a draft on screen (so it is never a tap on an event or a day). */
    private var draftGesture = false
    private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop

    /**
     * A long press at ([x], [y]) (this view's coordinates): when it is on the hours of a day and not
     * on an event, a one hour draft starts there and the finger still down moves it. False otherwise.
     */
    fun beginDraft(x: Float, y: Float): Boolean {
        val gridTop = headerH + bandH
        val day = dayAt(x) ?: return false
        if (pinching || multiTouch || y < gridTop || y > gridTop + (lastHour - firstHour) * hourH) return false
        if (placed.any { it.first.contains(x, y) }) return false
        val start = minuteAt(y - hourH / 4).coerceAtMost(lastHour * 60 - 60).coerceAtLeast(firstHour * 60)
        val d = Draft(day, start, (start + 60).coerceAtMost(lastHour * 60))
        draft = d
        draftGesture = true
        draftBorn = true
        draftMoved = false
        grabDraft(DRAFT_MOVE, x, y, d)
        // The finger went down before the draft was there: no tap from this gesture
        val cancel = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_CANCEL, x, y, 0)
        taps.onTouchEvent(cancel)
        cancel.recycle()
        invalidate()
        return true
    }

    private fun grabDraft(mode: Int, x: Float, y: Float, d: Draft) {
        draftMode = mode
        draftDownX = x
        draftDownY = y
        draftFromStart = d.startMin
        draftFromEnd = d.endMin
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    private var draftMoved = false

    /** Which part of the draft is at ([x], [y]): an edge (a bit beyond it too), the body, or nothing. */
    private fun draftPart(d: Draft, x: Float, y: Float): Int {
        val r = draftRect(d)
        val reach = dp(18f)
        if (d.day - weekStart !in 0..6 || x < r.left - dp(6f) || x > r.right + dp(6f) || y < r.top - reach || y > r.bottom + reach) return DRAFT_NONE
        val edge = min(dp(12f), r.height() / 4)
        return when {
            y < r.top + edge -> DRAFT_TOP
            y > r.bottom - edge -> DRAFT_BOTTOM
            else -> DRAFT_MOVE
        }
    }

    /** The touches while a draft is on screen. */
    private fun draftTouch(event: MotionEvent, d: Draft) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                draftMoved = false
                val part = draftPart(d, event.x, event.y)
                if (part != DRAFT_NONE) grabDraft(part, event.x, event.y, d) else draftMode = DRAFT_NONE
            }

            MotionEvent.ACTION_MOVE -> {
                if (!draftMoved && (kotlin.math.abs(event.x - draftDownX) > slop || kotlin.math.abs(event.y - draftDownY) > slop)) draftMoved = true
                if (draftMode == DRAFT_NONE || !draftMoved) return
                draftDragging = true
                val shift = Math.round((event.y - draftDownY) / hourH * 60f / SNAP) * SNAP
                val lo = firstHour * 60
                val hi = lastHour * 60
                when (draftMode) {
                    DRAFT_MOVE -> {
                        val length = draftFromEnd - draftFromStart
                        d.startMin = (draftFromStart + shift).coerceIn(lo, (hi - length).coerceAtLeast(lo))
                        d.endMin = d.startMin + length
                        dayAt(event.x.coerceIn(gutter, colLeft(7) - gap - 1f))?.let { d.day = it }
                    }
                    DRAFT_TOP -> d.startMin = (draftFromStart + shift).coerceIn(lo, d.endMin - SNAP)
                    DRAFT_BOTTOM -> d.endMin = (draftFromEnd + shift).coerceIn(d.startMin + SNAP, hi)
                }
                invalidate()
            }

            MotionEvent.ACTION_UP -> {
                val mode = draftMode
                draftMode = DRAFT_NONE
                draftDragging = false
                if (!draftMoved && !draftBorn) {
                    // A tap: on the draft confirms it, elsewhere drops it
                    if (mode != DRAFT_NONE) onDraftConfirm(d.day, d.startMin, d.endMin) else clearDraft()
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                draftMode = DRAFT_NONE
                draftDragging = false
            }
        }
    }

    /** The draft was born in this gesture (lifting the finger then is not a tap on it). */
    private var draftBorn = false

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            pinching = true
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }

        override fun onScale(d: ScaleGestureDetector): Boolean {
            // Mostly the vertical spread counts: the hours stretch
            val factor = if (d.previousSpanY > dp(20f)) d.currentSpanY / d.previousSpanY else d.scaleFactor
            val old = zoom
            zoom = (zoom * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
            if (zoom != old) {
                // Keep the hour under the fingers in place
                val scroll = generateSequence(parent) { it.parent }.firstOrNull { it is ScrollView } as? ScrollView
                val focus = d.focusY - (headerH + bandH)
                val shift = focus * (zoom / old - 1f)
                refresh()
                if (scroll != null && shift != 0f) post { scroll.scrollBy(0, shift.toInt()) }
            }
            return true
        }

        override fun onScaleEnd(d: ScaleGestureDetector) {
            onZoomed(zoom)
        }
    })

    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (pinching) return false
            placed.lastOrNull { it.first.contains(e.x, e.y) }?.let {
                it.second.onTap()
                return true
            }
            val i = ((e.x - gutter) / colW).toInt()
            if (e.x >= gutter && i in 0..6) onDayTap(weekStart + i)
            return true
        }
    })

    /** The day (julian) of the column at [x] (this view's own coordinates); null on the hours' gutter. */
    fun dayAt(x: Float): Int? {
        val i = ((x - gutter) / colW).toInt()
        return if (x >= gutter && i in 0..6) weekStart + i else null
    }

    /** A second finger came down in this gesture: a pinch, never a tap. */
    private var multiTouch = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pinching = false
                multiTouch = false
                draftBorn = false
                draftDragging = false
                draftGesture = draft != null
            }

            MotionEvent.ACTION_POINTER_DOWN -> if (!multiTouch) {
                multiTouch = true
                // At once, before the fingers move: otherwise the list scrolls (or home takes the gesture)
                // while the spread is still too small for the pinch to start
                parent?.requestDisallowInterceptTouchEvent(true)
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                taps.onTouchEvent(cancel)
                cancel.recycle()
            }
        }
        scaler.onTouchEvent(event)
        val d = draft
        if (d != null || draftGesture) {
            // With a draft on screen the single finger is for it; two fingers still pinch
            if (d != null && !multiTouch && !scaler.isInProgress) draftTouch(event, d)
            return true
        }
        if (!multiTouch && event.pointerCount == 1 && !scaler.isInProgress) taps.onTouchEvent(event)
        return true
    }

    companion object {
        /** Room of the hours on the left of the columns (the weather row lines up its days after it). */
        const val GUTTER_DP = 20
        private const val BASE_HOUR_DP = 22f
        /** Shortest an hour gets when the grid is squeezed into its room. */
        private const val MIN_HOUR_DP = 5f
        private const val DEFAULT_FIRST = 8
        private const val DEFAULT_LAST = 20
        private const val MIN_TEXT_SP = 5.5f
        /** 1: the grid fills its room exactly. */
        const val MIN_ZOOM = 1f
        const val MAX_ZOOM = 5f
        private const val NOW_COLOR = 0xFFEF5350.toInt()
        /** The draft moves by quarters of an hour. */
        private const val SNAP = 15
        private const val DRAFT_NONE = 0
        private const val DRAFT_MOVE = 1
        private const val DRAFT_TOP = 2
        private const val DRAFT_BOTTOM = 3
    }
}
