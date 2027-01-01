package app.olauncher.ui.widgets

import app.olauncher.helper.RuggedDrawable
import app.olauncher.helper.Skin
import androidx.core.app.ActivityCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import android.app.Activity
import android.content.Context
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.olauncher.R
import app.olauncher.data.CalendarText
import app.olauncher.data.CalendarWidgetConfig
import app.olauncher.data.CalendarWidgetRepository
import app.olauncher.data.NO_DAY
import app.olauncher.data.NO_TIME
import app.olauncher.data.Todo
import app.olauncher.data.TodoDone
import app.olauncher.data.TodoStore
import app.olauncher.data.WeatherIcons
import app.olauncher.data.WeatherRepository
import app.olauncher.helper.CalendarEvents
import app.olauncher.helper.FontManager
import app.olauncher.helper.Haptics
import app.olauncher.helper.Motion
import app.olauncher.helper.dpToPx
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.MenuEntry
import app.olauncher.helper.showDropdown
import app.olauncher.helper.showMenuDialog
import app.olauncher.helper.showMultiSelectDialog
import app.olauncher.helper.showToast
import app.olauncher.ui.todo.TODO_LATE_COLOR
import app.olauncher.ui.todo.TodoActivity
import app.olauncher.ui.todo.TodoCheckView
import app.olauncher.ui.todo.TodoEditActivity
import app.olauncher.ui.todo.TodoLabels
import app.olauncher.ui.todo.TodoSpans
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * The launcher's own calendar widget: the events of the selected day (or of a few days from it)
 * with a colored mark for their calendar, the time left / to the start and a progress bar for the
 * ones in progress. A side swipe (or the optional arrows) moves between days, the header adds
 * events or todos; tapping an event opens it in the calendar app. Long press moves it or opens its
 * menu (with the settings), like any widget on home.
 *
 * The todos of the ToDo app show on their due date (the late ones on today, in red) with a circle
 * to mark them done; where they go among the events and what happens once done is in the settings.
 *
 * A tap on the week number (or the + menu) switches to the whole week as a grid of hours
 * ([WeekGridView]); a tap on a day there goes back to its list.
 */
class CalendarWidgetView(
    private val activity: Activity,
    val widgetId: Int,
    private val scope: CoroutineScope,
) : FrameLayout(activity), app.olauncher.ui.HomeScrollView.SideSwipeOwner {

    val touch = GridItemTouch(this)

    private val repo = CalendarWidgetRepository(activity)
    var config: CalendarWidgetConfig = repo.load(widgetId)
        private set

    /** Days from today of the first day shown. */
    private var offset = 0
    private var events: List<CalendarEvents.Event> = emptyList()
    private var loadedDay = Int.MIN_VALUE
    private var loadJob: Job? = null
    private val themePrimary = activity.getColorFromAttr(R.attr.primaryColor)
    /** Rugged look: the ink of the displays, and the polymer's colours for what is around them. */
    private val lcdInk = Skin.lcdInk(activity)
    private val poly = Skin.palette(activity)
    /** The texts' color: the theme's, or the one chosen for the transparent mode. */
    private val primary: Int
        get() = if (lcd) lcdInk else if (!config.transparent) themePrimary else when (config.transparentText) {
            CalendarWidgetConfig.TEXT_WHITE -> Color.WHITE
            CalendarWidgetConfig.TEXT_DARK -> DARK_TEXT
            else -> themePrimary
        }
    /** A look is on (see Skin): its panel and its clock face. */
    private val skinned = Skin.isOn(activity)
    /** Military and tactical looks: stencil clock in the accent colour, condensed type, military date, countdowns (T−08:54), H24. */
    private val tactical = Skin.military(activity)
    /**
     * Rugged look: the widget is an instrument on a screwed plate. Clock, weather, agenda and what is playing
     * are displays let into it ([glass]: their texts in [lcdInk]); the header's buttons, the todos' ticks and
     * the player's controls are keys; the battery is a scale of lights.
     */
    private val rugged = Skin.ruggedFull(activity)
    /** Whatever the widget's own ground is set to (card, opacity, transparent): the plate takes its place. */
    private val lcd get() = rugged
    /** The pieces below are made for one or the other. */
    private val builtLcd = lcd

    /** Rugged look: the widget has a display for the clock, also when a bigger clock above would take its place ([hideClock]). */
    val instrument get() = builtLcd

    /** A colour chosen in the settings, made readable on the display. */
    private fun shown(color: Int) = if (lcd) Skin.onLcd(activity, color) else color

    private fun glass(cutDp: Int = 4) = Skin.panel(activity, cutDp = cutDp, role = RuggedDrawable.Role.GLASS)
    private fun key(fill: Int = poly.panel, cutDp: Int = 5, padX: Int = 0, padY: Int = 0) =
        RuggedDrawable(RuggedDrawable.Role.KEY, fill, 0, cutDp.dpToPx().toFloat(), padX = padX.dpToPx().toFloat(), padY = padY.dpToPx().toFloat())

    /** The header's display in the rugged look: the clock, with the date over the week next to it. */
    private val headGlass = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val headLines = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    /** The header's keys on a row of their own, when they are too many to stay next to the display. */
    private val keyRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
    private val clockFace = Skin.clockFace(activity)
    private val bodyFace = Skin.bodyFace(activity)

    /** Rugged look: a word engraved in the plate, over the piece it names. */
    private fun plateLabel(textRes: Int) = TextView(activity).apply {
        text = activity.getString(textRes).uppercase(Locale.getDefault()).replace(".", "")
        textSize = 9.5f
        typeface = Typeface.create(bodyFace ?: Typeface.DEFAULT, Typeface.BOLD)
        letterSpacing = 0.1f
        includeFontPadding = false
        maxLines = 1
        setTextColor(poly.dim)
        // Engraved: a line of light under the letters
        setShadowLayer(1f, 0f, 1f, 0x30FFFFFF)
    }
    private val battLabel = plateLabel(R.string.ml_cal_battery_short)
    private val meteoLabel = plateLabel(R.string.ml_cal_label_weather)
    private val weatherLabels = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
    private val agendaLabel = plateLabel(R.string.ml_cal_label_agenda)
    /** The scale of lights is in the weather row now (its label follows it). */
    private var gaugeShown = false
    /** Rugged look, on the right of the clock's display when it has the whole row: next alarm, sunrise and sunset. */
    private val infoText = TextView(activity).apply {
        textSize = 12f
        includeFontPadding = false
        gravity = Gravity.END
        setLineSpacing(4.dpToPx().toFloat(), 1f)
    }
    private var infoRoom = false

    private val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    /** The next hours: hour, icon, temperature; a tap opens the Weather app (on the hour tapped). */
    private val weatherRow = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        isClickable = true
        setOnClickListener { app.olauncher.ui.weather.WeatherActivity.open(activity) }
    }
    private val header = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val dateText = text(CalendarText.HEADER).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setOnClickListener { CalendarEvents.openDay(activity, firstDay()) }
    }
    /** The week number; a tap switches between the day and the week grid. */
    private val weekText = text(CalendarText.WEEK).apply {
        maxLines = 1
        setOnClickListener { toggleWeek() }
    }
    private val weekGrid = WeekGridView(activity).apply {
        onDayTap = { day -> showDay(day) }
        onZoomed = { z -> updateConfig { it.weekZoom = z } }
        onDraftConfirm = { day, start, end ->
            clearDraft()
            app.olauncher.ui.calendar.EventEditActivity.create(activity, day, start, end)
        }
    }
    private val clockText = text(CalendarText.CLOCK).apply {
        maxLines = 1
        setOnClickListener { openClock() }
    }
    /** One tap: a new event on the day shown, a new todo, and the menu with the rest and the settings. */
    private val eventButton = iconButton(R.drawable.ic_cal_new_event, R.string.ml_cal_new_event) { CalendarEvents.addEvent(activity, firstDay()) }
    private val todoButton = iconButton(R.drawable.ic_cal_new_todo, R.string.ml_cal_new_todo) {
        TodoEditActivity.create(activity, maxOf(firstDay(), CalendarEvents.julianDay(System.currentTimeMillis())))
    }
    private val menuButton = iconButton(R.drawable.ic_m_settings, R.string.ml_cal_menu) { showMenu(it) }
    /** Cycles the todos shown: all, only those to do, none. */
    private val todoFilterButton = iconButton(R.drawable.ic_todo_show_all, R.string.ml_cal_todo_filter_title) {
        updateConfig { c -> c.todoFilter = (c.todoFilter + 1) % 3 }
        activity.showToast(activity.getString(FILTER_NAMES[config.todoFilter]))
    }
    /** Hides / shows again the calendars chosen in the settings; narrow, to leave room to the date. */
    private val calendarFilterButton = iconButton(R.drawable.ic_cal_filter, R.string.ml_cal_filter_title) { showCalendarFilter(it) }
    private val prevButton = iconButton(R.drawable.ic_cal_prev, R.string.ml_cal_prev) { moveDays(-1) }
    private val nextButton = iconButton(R.drawable.ic_cal_next, R.string.ml_cal_next) { moveDays(1) }
    private val buttons = listOf(calendarFilterButton, todoFilterButton, eventButton, todoButton, menuButton, prevButton, nextButton)
    private val headerSpacer = View(activity)
    /** Time passed toward a goal, as a percentage, on the right of the first day's title; a tap opens it. */
    private val goalCounter = GoalCounterView(activity, widgetId)
    private val divider = View(activity)
    private val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(activity).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(16.dpToPx())
        addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** What is playing, at the bottom while an app plays. */
    private val player = MediaPlayerBar(activity, lcd) { view, t -> styleText(view, t) }

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            if (rangeStart() != loadedDay) reload() else showEvents()
            // Home left on screen: the row moves on with the hours, and an old forecast is asked again
            if (config.showWeather && windowVisibility == VISIBLE) {
                if (WeatherRepository.shouldRetry(activity)) refreshWeather()
                else if (System.currentTimeMillis() / 3_600_000L != weatherHour) showWeather()
            }
            scheduleTick()
        }
    }
    private var observing = false
    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = reload()
    }

    init {
        clockText.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = 10.dpToPx()
        }
        dateText.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        weekText.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = 10.dpToPx()
        }
        header.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitDate() }
        // The hours shown depend on the width: again once it is known or changes
        weatherRow.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (v.width > 0 && v.width != weatherWidth) {
                weatherWidth = v.width
                v.post { showWeather() }
            }
        }
        // The week grid always fills the list's room: more of it without the weather row, less with the player
        scroll.addOnLayoutChangeListener { v, _, top, _, bottom, _, _, _, _ ->
            val room = bottom - top - v.paddingTop - v.paddingBottom
            if (room > 0 && room != weekGrid.fitHeight) v.post { weekGrid.fitHeight = room }
        }
        arrangeHeader()
        content.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (builtLcd) {
            weatherLabels.addView(battLabel, LinearLayout.LayoutParams(BATTERY_CELL_DP.dpToPx(), ViewGroup.LayoutParams.WRAP_CONTENT))
            weatherLabels.addView(meteoLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = 4.dpToPx() })
            content.addView(weatherLabels, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 8.dpToPx(); marginStart = 3.dpToPx()
            })
        }
        content.addView(weatherRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = if (builtLcd) 3.dpToPx() else 8.dpToPx(); bottomMargin = 2.dpToPx()
        })
        if (builtLcd) content.addView(agendaLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = 6.dpToPx(); marginStart = 3.dpToPx()
        })
        content.addView(divider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1.dpToPx()).apply {
            topMargin = 4.dpToPx(); bottomMargin = 6.dpToPx()
        })
        content.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            if (builtLcd) topMargin = 3.dpToPx()
        })
        content.addView(player, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = if (builtLcd) 8.dpToPx() else 4.dpToPx()
        })
        if (builtLcd) {
            headGlass.background = glass()
            headGlass.minimumHeight = 44.dpToPx()
            scroll.background = glass(6)
            scroll.setPadding(10.dpToPx(), 8.dpToPx(), 10.dpToPx(), 8.dpToPx())
        }
        addView(content, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        applyTopInset()
        isClickable = true
        isLongClickable = true
        applyConfig()
    }

    /** A long date shrinks (ellipsized) instead of pushing the week number and the buttons out. */
    private fun fitDate() {
        // In the display the date has a line of its own
        if (builtLcd) return
        if (header.width == 0) return
        fun need(v: View): Int {
            if (!v.isVisible) return 0
            val lp = v.layoutParams as LinearLayout.LayoutParams
            val w = if (v is TextView) (v.paint.measureText(v.text.toString()) + v.paddingLeft + v.paddingRight).toInt() + 1
            else lp.width.coerceAtLeast(0)
            return w + lp.marginStart + lp.marginEnd
        }
        val others = need(clockText) + need(weekText) + buttons.sumOf { need(it) }
        val max = (header.width - header.paddingLeft - header.paddingRight - others).coerceAtLeast(0)
        if (dateText.maxWidth != max) header.post { dateText.maxWidth = max }
    }

    // ---------------------------------------------------------------- touch: long press moves the widget, side swipe changes day

    override val ownsSideSwipes get() = config.swipeDays

    private val touchSlop = android.view.ViewConfiguration.get(activity).scaledTouchSlop
    private var swipeDownX = 0f
    private var swipeDownY = 0f
    private var swiping = false

    /** True once the finger moved sideways enough to be a day swipe (not before a long press). */
    private fun trackSwipe(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeDownX = ev.rawX
                swipeDownY = ev.rawY
                swiping = false
            }

            MotionEvent.ACTION_MOVE -> if (!swiping && config.swipeDays && !touch.longPressed && ev.pointerCount == 1) {
                val dx = ev.rawX - swipeDownX
                val dy = ev.rawY - swipeDownY
                if (abs(dx) > touchSlop * 2 && abs(dx) > abs(dy) * 1.5f) {
                    swiping = true
                    touch.cancel()
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
        }
        return swiping
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) onTouched?.invoke()
        trackDoubleTap(ev)
        return super.dispatchTouchEvent(ev)
    }

    private var tapDownX = 0f
    private var tapDownY = 0f
    private var lastTapUp = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f

    /** A double tap anywhere on the widget brings it back to today (seen before the children get the taps). */
    private fun trackDoubleTap(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tapDownX = ev.rawX
                tapDownY = ev.rawY
            }

            MotionEvent.ACTION_UP -> {
                val moved = abs(ev.rawX - tapDownX) > touchSlop || abs(ev.rawY - tapDownY) > touchSlop
                if (moved || swiping || touch.longPressed) {
                    lastTapUp = 0L
                    return
                }
                val near = abs(ev.rawX - lastTapX) < touchSlop * 4 && abs(ev.rawY - lastTapY) < touchSlop * 4
                if (lastTapUp != 0L && ev.eventTime - lastTapUp <= android.view.ViewConfiguration.getDoubleTapTimeout() && near) {
                    lastTapUp = 0L
                    if (offset != 0) {
                        offset = 0
                        reload()
                    }
                    return
                }
                lastTapUp = ev.eventTime
                lastTapX = ev.rawX
                lastTapY = ev.rawY
            }

            MotionEvent.ACTION_CANCEL -> lastTapUp = 0L
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (touch.intercept(ev)) return true
        return trackSwipe(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!touch.longPressed) trackSwipe(event)
        if (!swiping) return touch.touch(event)
        val dx = event.rawX - swipeDownX
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                slide.translationX = dx
                slide.alpha = 1f - (abs(dx) / width.coerceAtLeast(1)).coerceAtMost(1f) * 0.6f
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                swiping = false
                val commit = event.actionMasked == MotionEvent.ACTION_UP && abs(dx) > minOf(width / 5f, 80f * resources.displayMetrics.density)
                if (commit) slideTo(if (dx < 0) 1 else -1)
                else slide.animate().translationX(0f).alpha(1f).setInterpolator(Motion.spring).setDuration(Motion.SPRING_MS).start()
            }
        }
        return true
    }

    /**
     * What follows the finger when the days are swiped: everything, or with the rugged look only the agenda's lines
     * inside their display (an instrument's pieces stay where they are screwed).
     */
    private val slide: View get() = if (builtLcd) list else content

    /** Slides the days out on the side of the swipe and the new ones in from the other side. */
    private fun slideTo(direction: Int) {
        val w = width.toFloat()
        slide.animate().translationX(-direction * w).alpha(0f).setInterpolator(Motion.ease).setDuration(120).withEndAction {
            moveDays(direction)
            slide.translationX = direction * w * 0.4f
            slide.animate().translationX(0f).alpha(1f).setInterpolator(Motion.spring).setDuration(Motion.SPRING_MS).start()
        }.start()
    }

    /** A touch on home at [rawX], [rawY]: outside the widget it brings the widget back to today. */
    private fun touchedAt(rawX: Int, rawY: Int) {
        if (offset == 0 || !isShown) return
        val loc = IntArray(2).also { getLocationOnScreen(it) }
        if (rawX in loc[0] until loc[0] + width && rawY in loc[1] until loc[1] + height) return
        offset = 0
        reload()
    }

    /** Forward ([direction] 1) or back (-1) by as many days as are shown (a week in the week grid). */
    private fun moveDays(direction: Int) {
        offset += direction * if (config.weekView) 7 else config.days
        reload()
    }

    private fun toggleWeek() = updateConfig { it.weekView = !it.weekView }

    /** From the week grid: the list of [day]. */
    private fun showDay(day: Int) {
        offset = day - CalendarEvents.julianDay(System.currentTimeMillis())
        updateConfig { it.weekView = false }
    }

    /** The list scrolling takes the gesture: no long press then. */
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (disallowIntercept) touch.cancel()
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }

    override fun cancelLongPress() {
        super.cancelLongPress()
        touch.cancel()
    }

    // ---------------------------------------------------------------- lifecycle

    private val todoListener: () -> Unit = { if (isAttachedToWindow) showEvents() }

    // ---------------------------------------------------------------- weather

    private var weatherJob: Job? = null
    private var hadLocation = false

    private fun refreshWeather(force: Boolean = false) {
        if (!config.showWeather) return
        hadLocation = WeatherRepository.hasPermission(activity)
        showWeather()
        if (!hadLocation || weatherJob?.isActive == true) return
        if (!force && !WeatherRepository.isStale(activity)) return
        val ctx = activity.applicationContext
        weatherJob = scope.launch {
            WeatherRepository.refresh(ctx, force)
            if (isAttachedToWindow) showWeather()
        }
    }

    /** The hour the row was last drawn in. */
    private var weatherHour = 0L

    private fun showWeather() {
        gaugeShown = false
        drawWeather()
        if (!builtLcd) return
        weatherLabels.isVisible = weatherRow.isVisible
        battLabel.isVisible = gaugeShown
        meteoLabel.isVisible = config.showWeather
        updateInfo()
    }

    /** Rugged look: what the clock's display says on its right, when it has the room. */
    private fun updateInfo() {
        if (!builtLcd) return
        val now = System.currentTimeMillis()
        val time = android.text.format.DateFormat.getTimeFormat(activity)
        val lines = android.text.SpannableStringBuilder()
        val alarm = try {
            activity.getSystemService(android.app.AlarmManager::class.java)?.nextAlarmClock?.triggerTime
        } catch (e: Exception) {
            null
        }
        if (alarm != null && alarm > now) {
            val soon = alarm - now < 24 * 3_600_000L
            val day = if (soon) "" else SimpleDateFormat("EEE", Locale.getDefault()).format(Date(alarm)).uppercase(Locale.getDefault()).replace(".", "") + " "
            lines.append(TodoSpans.icon(activity, R.drawable.ic_m_alarm, lcdInk, 13.dpToPx())).append(" ").append(day).append(time.format(Date(alarm)))
        }
        val today = CalendarEvents.julianDay(now)
        val sun = if (config.showWeather) WeatherRepository.cached(activity)?.days?.firstOrNull { CalendarEvents.julianDay(it.time) == today } else null
        if (sun != null && sun.sunrise > 0 && sun.sunset > 0) {
            if (lines.isNotEmpty()) lines.append("\n")
            lines.append("\u2191 ").append(time.format(Date(sun.sunrise))).append("  \u2193 ").append(time.format(Date(sun.sunset)))
        }
        infoText.typeface = bodyFace ?: Typeface.DEFAULT
        infoText.setTextColor(ColorUtils.setAlphaComponent(lcdInk, 0xC8))
        infoText.text = lines
        infoText.isVisible = infoRoom && lines.isNotEmpty()
    }

    private fun drawWeather() {
        weatherHour = System.currentTimeMillis() / 3_600_000L
        weatherRow.removeAllViews()
        val battery = config.showBattery && batteryLevel >= 0
        // Week grid: the weather of its seven days, each above its column
        if (config.weekView && config.showWeather && (WeatherRepository.hasPermission(activity) || WeatherRepository.cached(activity) != null)) {
            showWeekWeather()
            return
        }
        weatherRow.isVisible = config.showWeather || battery
        if (battery) addBatteryCell()
        if (!config.showWeather) return
        if (!WeatherRepository.hasPermission(activity) && WeatherRepository.cached(activity) == null) {
            weatherRow.addView(text(CalendarText.STATUS).apply {
                setText(R.string.ml_w_no_location)
                if (lcd) setTextColor(poly.text)
                alpha = 0.7f
                setPadding(0, 6.dpToPx(), 0, 6.dpToPx())
                setOnClickListener {
                    ActivityCompat.requestPermissions(activity, arrayOf(android.Manifest.permission.ACCESS_COARSE_LOCATION), REQUEST_LOCATION)
                }
            })
            return
        }
        // Today: the next hours; another day: every two hours around 14:00, as many as fit (8-20 for seven,
        // 6-22 for nine...), if the forecast gets there
        val forecast = WeatherRepository.cached(activity)
        val today = CalendarEvents.julianDay(System.currentTimeMillis())
        val day = firstDay()
        // As many hours as fit the width (at least seven), the battery's place taken out
        val count = weatherSlots(battery)
        val hours = if (day == today) forecast?.upcoming()?.take(count).orEmpty()
        else {
            // Even hours 0-22: a window of [count] centred on 14:00, kept inside the day
            val start = (7 - (count - 1) / 2).coerceIn(0, (12 - count).coerceAtLeast(0))
            val wanted = (start until start + count).map { it * 2 }.toSet()
            forecast?.hours?.filter {
                CalendarEvents.julianDay(it.time) == day && ((it.time - CalendarEvents.dayStart(day)) / 3_600_000L).toInt() in wanted
            }.orEmpty().take(count)
        }
        val now = day == today
        hours.forEachIndexed { i, h ->
            val current = now && i == 0
            weatherRow.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, 4.dpToPx(), 0, 4.dpToPx())
                // A tap on an hour opens the Weather app right on it
                setOnClickListener { app.olauncher.ui.weather.WeatherActivity.open(activity, h.time) }
                addView(text(CalendarText.STATUS).apply {
                    text = if (current) activity.getString(R.string.ml_w_now) else WeatherIcons.hourLabel(h.time)
                    textSize = 11f
                    alpha = if (current) 0.9f else 0.55f
                    typeface = Typeface.DEFAULT
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(ImageView(activity).apply {
                    setImageResource(WeatherIcons.icon(h.code, h.isDay))
                    // On the display: one ink, like its texts
                    if (lcd) setColorFilter(primary, PorterDuff.Mode.SRC_IN)
                },
                    LinearLayout.LayoutParams(22.dpToPx(), 22.dpToPx()).apply { topMargin = 4.dpToPx(); bottomMargin = 4.dpToPx() })
                addView(text(CalendarText.TIME, if (current) Typeface.BOLD else Typeface.NORMAL).apply {
                    text = activity.getString(R.string.ml_w_degrees, Math.round(h.temp))
                    textSize = 13f
                    gravity = Gravity.CENTER
                    if (!current) alpha = 0.85f
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                if (lcd) background = glass(3)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (lcd) {
                    marginStart = 2.dpToPx(); marginEnd = 2.dpToPx()
                }
            })
        }
        if (hours.isEmpty() && !battery) weatherRow.isVisible = false
    }

    /**
     * The days of the week grid: icon and highest / lowest temperature, lined up with the grid's columns (after its
     * hours' gutter); the days the forecast doesn't reach stay empty. A tap opens the Weather app on that day.
     */
    private fun showWeekWeather() {
        val days = WeatherRepository.cached(activity)?.days.orEmpty()
        val monday = rangeStart()
        val today = CalendarEvents.julianDay(System.currentTimeMillis())
        weatherRow.addView(View(activity), LinearLayout.LayoutParams(WeekGridView.GUTTER_DP.dpToPx(), 1))
        var any = false
        for (i in 0 until 7) {
            val day = monday + i
            val d = days.firstOrNull { CalendarEvents.julianDay(it.time) == day }
            val cell = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, 4.dpToPx(), 0, 4.dpToPx())
            }
            if (d != null) {
                any = true
                val current = day == today
                cell.setOnClickListener { app.olauncher.ui.weather.WeatherActivity.open(activity, d.time + 12 * 3_600_000L) }
                cell.addView(ImageView(activity).apply {
                    setImageResource(WeatherIcons.icon(d.code, true))
                    if (lcd) setColorFilter(primary, PorterDuff.Mode.SRC_IN)
                },
                    LinearLayout.LayoutParams(22.dpToPx(), 22.dpToPx()).apply { bottomMargin = 4.dpToPx() })
                cell.addView(text(CalendarText.TIME, if (current) Typeface.BOLD else Typeface.NORMAL).apply {
                    text = activity.getString(R.string.ml_w_degrees, Math.round(d.max))
                    textSize = 13f
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                cell.addView(text(CalendarText.STATUS).apply {
                    text = activity.getString(R.string.ml_w_degrees, Math.round(d.min))
                    textSize = 11f
                    alpha = 0.6f
                    typeface = Typeface.DEFAULT
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                if (lcd) cell.background = glass(3)
            }
            weatherRow.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (lcd) {
                    marginStart = 1.dpToPx(); marginEnd = 1.dpToPx()
                }
            })
        }
        weatherRow.isVisible = any
    }

    /** Hours of weather that fit the row: [HOUR_MIN_DP] each, between [WEATHER_HOURS] and [MAX_WEATHER_HOURS]. */
    private fun weatherSlots(battery: Boolean): Int {
        val w = weatherRow.width.takeIf { it > 0 } ?: (width - paddingLeft - paddingRight)
        if (w <= 0) return WEATHER_HOURS
        val free = w - if (battery) BATTERY_CELL_DP.dpToPx() else 0
        return (free / HOUR_MIN_DP.dpToPx()).coerceIn(WEATHER_HOURS, MAX_WEATHER_HOURS)
    }

    private var weatherWidth = 0

    // ---------------------------------------------------------------- battery (first cell of the weather row)

    private var batteryLevel = -1
    private var batteryCharging = false
    private var batteryRegistered = false
    private val batteryReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, intent: android.content.Intent) = onBattery(intent)
    }

    private fun watchBattery(on: Boolean) {
        if (on == batteryRegistered) return
        batteryRegistered = on
        try {
            if (on) activity.registerReceiver(batteryReceiver, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))?.let { onBattery(it) }
            else activity.unregisterReceiver(batteryReceiver)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /** The sticky battery broadcast comes often (voltage, temperature): redraw only when level or charging change. */
    private fun onBattery(intent: android.content.Intent) {
        val raw = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val status = intent.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
        val level = if (raw < 0) -1 else (raw * 100 / scale).coerceIn(0, 100)
        val charging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING || status == android.os.BatteryManager.BATTERY_STATUS_FULL
        if (level == batteryLevel && charging == batteryCharging) return
        batteryLevel = level
        batteryCharging = charging
        if (isAttachedToWindow && config.showBattery) showWeather()
    }

    /** Vertical battery between a label and the percentage, like the hours next to it; a tap opens the battery usage. */
    private fun addBatteryCell() {
        if (lcd) return addBatteryGauge()
        weatherRow.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 4.dpToPx(), 6.dpToPx(), 4.dpToPx())
            contentDescription = "${activity.getString(R.string.ml_battery_widget)} $batteryLevel%"
            setOnClickListener { openBatteryUsage() }
            addView(text(CalendarText.STATUS).apply {
                text = if (batteryCharging) "\u26A1" else activity.getString(R.string.ml_cal_battery_short)
                textSize = 11f
                alpha = if (batteryCharging) 0.9f else 0.55f
                typeface = Typeface.DEFAULT
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val outline = config.text(CalendarText.TIME).color.takeIf { it != 0 }?.let { shown(it) } ?: primary
            addView(BatteryIcon(activity, batteryLevel, outline),
                LinearLayout.LayoutParams(12.dpToPx(), 22.dpToPx()).apply { topMargin = 4.dpToPx(); bottomMargin = 4.dpToPx() })
            addView(text(CalendarText.TIME, Typeface.BOLD).apply {
                text = "$batteryLevel%"
                textSize = 13f
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // A thin line between the battery and the hours
        if (config.showWeather) weatherRow.addView(View(activity).apply {
            setBackgroundColor(ColorUtils.setAlphaComponent(primary, 0x30))
        }, LinearLayout.LayoutParams(1.dpToPx(), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            topMargin = 8.dpToPx(); bottomMargin = 8.dpToPx(); marginEnd = 2.dpToPx()
        })
    }

    /** Rugged look: a scale of lights dug into the plate, with the percentage under it. */
    private fun addBatteryGauge() {
        gaugeShown = true
        weatherRow.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = Skin.panel(activity, cutDp = 3, role = RuggedDrawable.Role.WELL)
            setPadding(6.dpToPx(), 6.dpToPx(), 6.dpToPx(), 4.dpToPx())
            minimumHeight = 54.dpToPx()
            contentDescription = "${activity.getString(R.string.ml_battery_widget)} $batteryLevel%"
            setOnClickListener { openBatteryUsage() }
            addView(LedScale(activity, batteryLevel, batteryCharging), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(TextView(activity).apply {
                text = if (batteryCharging) "\u26A1$batteryLevel" else batteryLevel.toString()
                textSize = 11f
                typeface = Typeface.create(bodyFace ?: Typeface.DEFAULT, Typeface.BOLD)
                includeFontPadding = false
                gravity = Gravity.CENTER
                setTextColor(poly.dim)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 3.dpToPx() })
        }, LinearLayout.LayoutParams((BATTERY_CELL_DP - 4).dpToPx(), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            marginEnd = 2.dpToPx()
            if (config.showWeather) marginStart = 2.dpToPx()
        })
    }

    /** Rugged look: a small light in the corner of a key that is on (a filter hiding something). */
    private class KeyLed : android.graphics.drawable.Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun draw(canvas: Canvas) {
            val d = 1.dpToPx().toFloat()
            val x = bounds.right - 8 * d
            val y = bounds.top + 8 * d
            paint.color = 0xA0000000.toInt()
            canvas.drawCircle(x, y, 3.8f * d, paint)
            paint.color = 0xFF58D36F.toInt()
            canvas.drawCircle(x, y, 2.6f * d, paint)
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    /** Five lights, lit from the bottom: green, orange under 30%, red under 15%. */
    private class LedScale(context: Context, private val level: Int, private val charging: Boolean) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            val gap = 2f * d
            val h = (height - gap * 4) / 5f
            if (h <= 0f) return
            val lit = if (level <= 0) 0 else ((level + 19) / 20).coerceIn(1, 5)
            val on = when {
                level < 15 -> 0xFFFF5A4D.toInt()
                level < 30 -> 0xFFFFA23C.toInt()
                else -> 0xFF58D36F.toInt()
            }
            for (i in 0 until 5) {
                val top = height - (i + 1) * h - i * gap
                rect.set(0f, top, width.toFloat(), top + h)
                // Charging: the highest light blinks
                val blink = charging && level < 100 && i == lit - 1 && (android.os.SystemClock.uptimeMillis() / 700L) % 2L == 1L
                paint.color = if (i < lit && !blink) on else 0x99000000.toInt()
                canvas.drawRoundRect(rect, d, d, paint)
            }
            if (charging && level < 100) postInvalidateDelayed(700)
        }
    }

    private fun openBatteryUsage() {
        for (intent in listOf(android.content.Intent(android.content.Intent.ACTION_POWER_USAGE_SUMMARY),
            android.content.Intent(android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS))) {
            try {
                activity.startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
    }

    /** Upright battery outline (tip on top) filled from the bottom: green, orange under 30%, red under 15%. */
    private class BatteryIcon(context: Context, private val level: Int, private val outline: Int) : View(context) {
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * resources.displayMetrics.density
            color = outline
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when {
                level < 15 -> 0xFFE05252.toInt()
                level < 30 -> 0xFFE8912F.toInt()
                else -> 0xFF3DB06B.toInt()
            }
        }
        private val tip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = outline }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            val sw = stroke.strokeWidth
            val tipH = 2f * d
            val w = width.toFloat()
            val h = height.toFloat()
            rect.set(w * 0.3f, 0f, w * 0.7f, tipH + sw / 2)
            canvas.drawRoundRect(rect, d, d, tip)
            rect.set(sw / 2, tipH + sw / 2, w - sw / 2, h - sw / 2)
            canvas.drawRoundRect(rect, 2.5f * d, 2.5f * d, stroke)
            val inset = sw * 1.8f
            val innerTop = tipH + inset
            val innerH = h - inset - innerTop
            val top = h - inset - innerH * level / 100f
            if (level > 0) {
                rect.set(inset, top, w - inset, h - inset)
                canvas.drawRoundRect(rect, d, d, fill)
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached += this
        watchBattery(config.showBattery)
        TodoStore.addListener(todoListener)
        observe()
        reload()
        refreshWeather()
        scheduleTick()
    }

    override fun onDetachedFromWindow() {
        attached -= this
        watchBattery(false)
        TodoStore.removeListener(todoListener)
        handler.removeCallbacks(tick)
        if (observing) {
            activity.contentResolver.unregisterContentObserver(observer)
            observing = false
        }
        loadJob?.cancel()
        super.onDetachedFromWindow()
    }

    /** Back on home (from the calendar app or the permission prompt): fresh data. */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isAttachedToWindow) {
            observe()
            reload()
            refreshWeather()
        }
    }

    /** The permission prompt is a dialog over home: it doesn't hide the window, only takes the focus. */
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && CalendarEvents.hasPermission(activity) != hadPermission) {
            observe()
            reload()
        }
        if (hasWindowFocus && config.showWeather && WeatherRepository.hasPermission(activity) != hadLocation) refreshWeather(force = true)
    }

    private fun observe() {
        if (observing || !CalendarEvents.hasPermission(activity)) return
        observing = try {
            activity.contentResolver.registerContentObserver(CalendarContract.CONTENT_URI, true, observer)
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Next run at the start of the next minute. */
    private fun scheduleTick() {
        handler.removeCallbacks(tick)
        val now = System.currentTimeMillis()
        handler.postDelayed(tick, 60_000L - now % 60_000L + 200)
    }

    // ---------------------------------------------------------------- data

    private fun firstDay() = CalendarEvents.julianDay(System.currentTimeMillis()) + offset

    /** Monday of the week of [day] (Julian day 0 is a Monday). */
    private fun weekStart(day: Int) = day - Math.floorMod(day, 7)

    /** The first day loaded: the selected one, or the Monday of its week in the week grid. */
    private fun rangeStart() = if (config.weekView) weekStart(firstDay()) else firstDay()

    /** Settings changed (from the settings dialog): saves and redraws. */
    fun updateConfig(change: (CalendarWidgetConfig) -> Unit) {
        change(config)
        repo.save(widgetId, config)
        applyConfig()
        reload()
    }

    private var hadPermission = false

    fun reload() {
        val first = rangeStart()
        updateHeader()
        if (isAttachedToWindow) showWeather()
        hadPermission = CalendarEvents.hasPermission(activity)
        if (!hadPermission) {
            // The todos show anyway, under the request
            loadJob?.cancel()
            events = emptyList()
            loadedDay = first
            showEvents()
            return
        }
        val last = first + (if (config.weekView) 7 else config.days) - 1
        val cfg = config
        val ctx = activity.applicationContext
        loadJob?.cancel()
        loadJob = scope.launch {
            val found = withContext(Dispatchers.IO) { CalendarEvents.events(ctx, first, last, cfg) }
            events = found
            loadedDay = first
            showEvents()
        }
    }

    // ---------------------------------------------------------------- drawing

    private fun applyConfig() {
        // From display to transparent or back: home is built again with the other inks
        if (lcd != builtLcd) {
            activity.recreate()
            return
        }
        header.isVisible = config.showHeader
        divider.isVisible = config.showHeader && !lcd
        divider.setBackgroundColor(ColorUtils.setAlphaComponent(primary, 0x50))
        styleText(dateText, CalendarText.HEADER)
        val iconSize = (config.text(CalendarText.HEADER).sizeSp * 1.35f).toInt().dpToPx()
        val tint = config.text(CalendarText.HEADER).color.takeIf { it != 0 }?.let { shown(it) } ?: primary
        if (lcd) buttons.forEach {
            // Keys of the plate: placed by arrangeInstrument, once it is known which ones show
            // The two that add something stand out in the accent
            it.setColorFilter(if (it === eventButton || it === todoButton) poly.accent else poly.text, PorterDuff.Mode.SRC_IN)
            if (it.background !is RuggedDrawable) it.background = key(padX = KEY_GAP_DP, padY = KEY_GAP_DP)
        } else {
            buttons.forEach {
                it.layoutParams = LinearLayout.LayoutParams(iconSize + 16.dpToPx(), iconSize + 12.dpToPx())
                it.setColorFilter(tint, PorterDuff.Mode.SRC_IN)
            }
            // Slightly smaller and with little side padding: the date keeps its room
            val filterIcon = iconSize * 85 / 100
            calendarFilterButton.layoutParams = LinearLayout.LayoutParams(filterIcon + 4.dpToPx(), iconSize + 12.dpToPx())
            calendarFilterButton.setPadding(2.dpToPx(), 6.dpToPx(), 2.dpToPx(), 6.dpToPx())
        }
        calendarFilterButton.isVisible = config.quickCalendars.isNotEmpty()
        calendarFilterButton.setImageResource(if (config.filtering) R.drawable.ic_cal_filter_on else R.drawable.ic_cal_filter)
        todoFilterButton.setImageResource(
            when (config.todoFilter) {
                CalendarWidgetConfig.TODO_HIDE_DONE -> R.drawable.ic_todo_hide_done
                CalendarWidgetConfig.TODO_HIDE_ALL -> R.drawable.ic_todo_hide_all
                else -> R.drawable.ic_todo_show_all
            }
        )
        todoFilterButton.contentDescription = activity.getString(FILTER_NAMES[config.todoFilter])
        if (lcd) {
            calendarFilterButton.foreground = if (config.filtering) KeyLed() else null
            todoFilterButton.foreground = if (config.todoFilter == CalendarWidgetConfig.TODO_HIDE_DONE || config.todoFilter == CalendarWidgetConfig.TODO_HIDE_ALL) KeyLed() else null
        }
        prevButton.isVisible = config.showArrows
        nextButton.isVisible = config.showArrows
        if (lcd) arrangeInstrument(iconSize)
        styleText(clockText, CalendarText.CLOCK)
        clockText.isVisible = if (lcd) config.showClock || hideClock else config.showClock && !hideClock
        // The simple view's big clock, in the display instead of above the widget
        if (lcd && hideClock) clockText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 46f)
        dateText.maxLines = if (lcd && hideClock) 2 else 1
        styleText(weekText, CalendarText.WEEK)
        if (config.text(CalendarText.WEEK).color == 0) weekText.alpha = 0.6f else weekText.alpha = 1f
        weekText.isVisible = config.showWeek
        player.skipBack = config.skipBack
        player.skipForward = config.skipForward
        player.active = config.showPlayer
        player.applyStyle()
        background = when {
            // Transparent: the texts straight on the wallpaper
            lcd -> Skin.panel(activity, cutDp = 12, screws = true)
            config.transparent -> null
            // A look: its panel (two cut corners, or a sheet of glass)
            skinned && (config.card || config.background > 0) -> Skin.panel(activity, cutDp = 12, radiusDp = 22).apply {
                if (!config.card) alpha = config.background * 255 / 100
            }
            // A card like the menus' (the opacity setting fades its ground, the border stays)
            config.card -> GradientDrawable().apply {
                cornerRadius = 20.dpToPx().toFloat()
                val alpha = if (config.background > 0) config.background * 255 / 100 else 255
                setColor(ColorUtils.setAlphaComponent(activity.getColorFromAttr(R.attr.cardColor), alpha))
                setStroke(1.dpToPx(), activity.getColorFromAttr(R.attr.cardStrokeColor))
            }
            config.background > 0 -> GradientDrawable().apply {
                cornerRadius = 16.dpToPx().toFloat()
                setColor(ColorUtils.setAlphaComponent(activity.getColorFromAttr(R.attr.primaryInverseColor), config.background * 255 / 100))
            }
            else -> null
        }
        if (lcd) setPadding(12.dpToPx(), 14.dpToPx(), 12.dpToPx(), 12.dpToPx())
        else if (config.card && !config.transparent) setPadding(14.dpToPx(), 12.dpToPx(), 14.dpToPx(), 10.dpToPx()) else setPadding(12.dpToPx(), 8.dpToPx(), 12.dpToPx(), 8.dpToPx())
        if (isAttachedToWindow) {
            watchBattery(config.showBattery)
            showWeather()
        }
    }

    private fun updateHeader() {
        val first = firstDay()
        val start = CalendarEvents.dayStart(first)
        val sameYear = SimpleDateFormat("yyyy", Locale.getDefault()).let { it.format(Date(start)) == it.format(Date()) }
        val pattern = when {
            // Tactical theme: military date "VEN 06 NOV 26"
            tactical -> "EEE dd MMM yy"
            config.shortDate && sameYear -> "EEE d MMM"
            config.shortDate -> "EEE d MMM yyyy"
            sameYear -> "EEEE, d MMMM"
            else -> "EEEE, d MMMM yyyy"
        }
        // Some languages abbreviate with a dot ("sab." / "ott."): not in the short header
        dateText.text = SimpleDateFormat(pattern, Locale.getDefault()).format(Date(start)).uppercase(Locale.getDefault())
            .let { if (config.shortDate || tactical) it.replace(".", "") else it }
        clockText.text = android.text.format.DateFormat.getTimeFormat(activity).format(Date())
        weekText.text = activity.getString(R.string.ml_cal_week, isoWeek(start))
        if (config.weekView) {
            // The week's span: "26 OTT – 1 NOV"
            val monday = weekStart(first)
            val f = SimpleDateFormat(if (sameYear) "d MMM" else "d MMM yyyy", Locale.getDefault())
            dateText.text = (f.format(Date(CalendarEvents.dayStart(monday) + 43_200_000L)) + " – " +
                f.format(Date(CalendarEvents.dayStart(monday + 6) + 43_200_000L))).uppercase(Locale.getDefault()).replace(".", "")
        }
        weekText.paintFlags = if (config.weekView) weekText.paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
        else weekText.paintFlags and android.graphics.Paint.UNDERLINE_TEXT_FLAG.inv()
        fitDate()
        updateInfo()
    }

    private fun isoWeek(millis: Long): Int = java.util.Calendar.getInstance().apply {
        firstDayOfWeek = java.util.Calendar.MONDAY
        minimalDaysInFirstWeek = 4
        timeInMillis = millis
    }.get(java.util.Calendar.WEEK_OF_YEAR)

    private fun permissionRow() = text(CalendarText.TITLE).apply {
        setText(R.string.ml_cal_permission)
        alpha = 0.7f
        setPadding(0, 8.dpToPx(), 0, 8.dpToPx())
        setOnClickListener {
            ActivityCompat.requestPermissions(activity, arrayOf(android.Manifest.permission.READ_CALENDAR), REQUEST_CALENDAR)
        }
    }

    /** One line of a day: an event, a todo to do or a todo done, with where it goes in the day. */
    private sealed class Item(val group: Int, val minute: Int)
    private class EventItem(val event: CalendarEvents.Event, group: Int, minute: Int) : Item(group, minute)
    private class TodoItem(val todo: Todo, val lateDays: Int, group: Int, minute: Int) : Item(group, minute)
    private class DoneItem(val done: TodoDone, group: Int, minute: Int) : Item(group, minute)

    /** Completions just made with "disappear at once": shown with an undo for a few seconds. */
    private val undoable = mutableSetOf<Long>()

    private fun todoVisible(category: Long) = config.todoCategories.isEmpty() || category in config.todoCategories

    /** The first day's title with the goal counter on its right (moved there at every redraw). */
    private fun withGoalCounter(title: TextView): View {
        (goalCounter.parent as? ViewGroup)?.removeView(goalCounter)
        styleText(goalCounter, CalendarText.DAY)
        goalCounter.setPadding(8.dpToPx(), title.paddingTop, 0, title.paddingBottom)
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(goalCounter, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    /** Each day's title in the list, for what a long press was on. */
    private val dayTitles = mutableListOf<Pair<View, Int>>()

    private fun showEvents() {
        updateHeader()
        list.removeAllViews()
        dayTitles.clear()
        if (!CalendarEvents.hasPermission(activity)) list.addView(permissionRow())
        val now = System.currentTimeMillis()
        val today = CalendarEvents.julianDay(now)
        val nowMinute = ((now - CalendarEvents.dayStart(today)) / 60_000L).toInt()
        val first = loadedDay
        val todos = if (config.showTodos) TodoStore.todos(activity).filter { !it.done && it.due != NO_DAY && todoVisible(it.category) } else emptyList()
        val history = if (config.showTodos) TodoStore.history(activity).filter {
            todoVisible(it.category) && (!hidesDone() || it.at in undoable)
        } else emptyList()
        if (config.weekView) return showWeek(first, now, todos, history)
        for (day in first until first + config.days) {
            var dayEvents = events.filter { day in it.startDay..it.endDay && !config.hides(it.calendarId) }
            if (config.pastMode == CalendarWidgetConfig.PAST_HIDE) dayEvents = dayEvents.filter { !isPast(it, now) }
            // A todo not done on its day moves on to today, late
            val dayTodos = todos.filter { (it.due == day && day >= today) || (day == today && it.due < today) }
            val dayDone = history.filter { it.day == day }
            val title = text(CalendarText.DAY).apply {
                text = dayLabel(day)
                setPadding(0, if (list.childCount == 0) 0 else 10.dpToPx(), 0, 4.dpToPx())
            }
            val titleView = if (day == first) withGoalCounter(title) else title
            list.addView(titleView)
            dayTitles += titleView to day
            val eventItems = dayEvents.map { e ->
                if (e.allDay || e.startDay < day) EventItem(e, 0, 0)
                else EventItem(e, 3, ((e.begin - CalendarEvents.dayStart(day)) / 60_000L).toInt())
            }
            val todoItems = dayTodos.map { t ->
                val late = if (t.due < today) today - t.due else if (t.due == today && t.time != NO_TIME && t.time < nowMinute) 0 else -1
                when {
                    t.due < today -> TodoItem(t, late, 1, t.time)
                    t.time == NO_TIME -> TodoItem(t, late, 2, 0)
                    else -> TodoItem(t, late, 3, t.time)
                }
            } + dayDone.map { d -> if (d.time == NO_TIME) DoneItem(d, 2, 0) else DoneItem(d, 3, d.time) }
            val order = compareBy<Item>({ it.group }, { it.minute })
            val items = when (config.todoPlace) {
                CalendarWidgetConfig.TODO_MIXED -> (eventItems + todoItems).sortedWith(order)
                CalendarWidgetConfig.TODO_ABOVE -> todoItems.sortedWith(order) + eventItems
                else -> eventItems + todoItems.sortedWith(order)
            }
            if (items.isEmpty()) list.addView(text(CalendarText.TITLE).apply {
                setText(R.string.ml_cal_no_events)
                alpha = 0.5f
                setPadding(12.dpToPx(), 2.dpToPx(), 0, 2.dpToPx())
            })
            items.forEach { item ->
                list.addView(
                    when (item) {
                        is EventItem -> eventRow(item.event, day, now)
                        is TodoItem -> todoRow(item.todo, item.lateDays, now)
                        is DoneItem -> doneRow(item.done)
                    }
                )
            }
        }
    }

    // ---------------------------------------------------------------- week grid

    /** The week from [monday] as a grid: events and todos with a time at their hours, the rest on top. */
    private fun showWeek(monday: Int, now: Long, todos: List<Todo>, history: List<TodoDone>) {
        val today = CalendarEvents.julianDay(now)
        val items = mutableListOf<WeekGridView.Item>()
        val dimPast = config.pastMode == CalendarWidgetConfig.PAST_DIM
        for (day in monday until monday + 7) {
            val dayStart = CalendarEvents.dayStart(day)
            events.filter { day in it.startDay..it.endDay && !config.hides(it.calendarId) }.forEach { e ->
                val past = isPast(e, now)
                if (past && config.pastMode == CalendarWidgetConfig.PAST_HIDE) return@forEach
                val title = e.title.ifBlank { activity.getString(R.string.ml_cal_no_title) }
                val open = { CalendarEvents.openEvent(activity, e) }
                if (e.allDay) {
                    items += WeekGridView.Item(day, 0, 0, true, title, e.color, past && dimPast, open)
                } else {
                    val start = if (e.startDay < day) 0 else ((e.begin - dayStart) / 60_000L).toInt()
                    val end = if (e.endDay > day) 24 * 60 else ((e.end - dayStart) / 60_000L).toInt()
                    // Ends at this midnight: nothing left of it on this day
                    if (e.startDay < day && end <= 0) return@forEach
                    items += WeekGridView.Item(day, start, end.coerceAtLeast(start), false, title, e.color, past && dimPast, open)
                }
            }
            // A todo not done on its day moves on to today, late (no time then: on top)
            todos.filter { (it.due == day && day >= today) || (day == today && it.due < today) }.forEach { t ->
                val open = { TodoEditActivity.edit(activity, t.id) }
                val color = if (t.due < today) TODO_LATE_COLOR else todoColor(t.category)
                if (t.time != NO_TIME && t.due == day) items += WeekGridView.Item(day, t.time, t.time + 30, false, "○ " + t.title, color, false, open)
                else items += WeekGridView.Item(day, 0, 0, true, "○ " + t.title, color, false, open)
            }
            history.filter { it.day == day }.forEach { d ->
                val open = { if (TodoStore.get(activity, d.todoId) != null) TodoEditActivity.edit(activity, d.todoId) else TodoActivity.open(activity) }
                if (d.time != NO_TIME) items += WeekGridView.Item(day, d.time, d.time + 30, false, "✓ " + d.title, todoColor(d.category), true, open)
                else items += WeekGridView.Item(day, 0, 0, true, "✓ " + d.title, todoColor(d.category), true, open)
            }
        }
        weekGrid.weekStart = monday
        weekGrid.items = items
        weekGrid.zoom = config.weekZoom
        weekGrid.fixedFirst = config.weekFrom
        weekGrid.fixedLast = config.weekTo
        weekGrid.textColor = config.text(CalendarText.TITLE).color.takeIf { it != 0 }?.let { shown(it) } ?: primary
        weekGrid.typeface = FontManager.typeface(activity, config.text(CalendarText.TITLE).font) ?: Typeface.DEFAULT
        weekGrid.maxTextSp = (config.text(CalendarText.TITLE).sizeSp * 0.6f).coerceIn(7f, 12f)
        (weekGrid.parent as? ViewGroup)?.removeView(weekGrid)
        list.addView(weekGrid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        weekGrid.refresh()
    }

    // ---------------------------------------------------------------- calendar filter

    /**
     * Drop-down under the filter button: on top the events already over (hide / show), then the
     * calendars it handles; a tap hides / shows one (it stays open).
     */
    private fun showCalendarFilter(anchor: View) {
        if (!CalendarEvents.hasPermission(activity)) return activity.showToast(activity.getString(R.string.ml_cal_permission))
        val ctx = activity.applicationContext
        scope.launch {
            val calendars = withContext(Dispatchers.IO) { CalendarEvents.calendars(ctx) }.filter { it.id in config.quickCalendars }
            val secondary = activity.getColorFromAttr(R.attr.secondaryTextColor)
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(6.dpToPx(), 6.dpToPx(), 6.dpToPx(), 6.dpToPx())
                background = GradientDrawable().apply {
                    cornerRadius = 16.dpToPx().toFloat()
                    setColor(activity.getColorFromAttr(R.attr.cardColor))
                    setStroke(1.dpToPx(), activity.getColorFromAttr(R.attr.cardStrokeColor))
                }
            }
            val ripple = TypedValue().also { activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId

            /** A row with a [lead] mark, its [label] and a check while shown; a tap calls [toggle]. */
            fun toggleRow(lead: View, label: String, shown: () -> Boolean, toggle: () -> Unit) {
                val check = ImageView(activity).apply {
                    setImageResource(R.drawable.ic_m_check)
                    imageTintList = android.content.res.ColorStateList.valueOf(themePrimary)
                }
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = 46.dpToPx()
                    setPadding(10.dpToPx(), 0, 10.dpToPx(), 0)
                    if (ripple != 0) setBackgroundResource(ripple)
                    isClickable = true
                }
                row.addView(lead, LinearLayout.LayoutParams(12.dpToPx(), 12.dpToPx()).apply { marginEnd = 12.dpToPx() })
                row.addView(TextView(activity).apply {
                    text = label
                    textSize = 15f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(themePrimary)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(check, LinearLayout.LayoutParams(20.dpToPx(), 20.dpToPx()).apply { marginStart = 8.dpToPx() })
                fun paint() {
                    check.isVisible = shown()
                    row.alpha = if (shown()) 1f else 0.5f
                }
                paint()
                row.setOnClickListener {
                    toggle()
                    paint()
                }
                card.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }

            // Events already over: hidden, or back as they were before (dimmed or shown)
            toggleRow(ImageView(activity).apply {
                setImageResource(R.drawable.ic_m_event)
                imageTintList = android.content.res.ColorStateList.valueOf(secondary)
            }, activity.getString(R.string.ml_cal_filter_past), { config.pastMode != CalendarWidgetConfig.PAST_HIDE }) {
                updateConfig { c ->
                    if (c.pastMode == CalendarWidgetConfig.PAST_HIDE) c.pastMode = c.shownPastMode
                    else {
                        c.shownPastMode = c.pastMode
                        c.pastMode = CalendarWidgetConfig.PAST_HIDE
                    }
                }
            }

            if (calendars.isNotEmpty()) {
                card.addView(View(activity).apply { setBackgroundColor(activity.getColorFromAttr(R.attr.cardStrokeColor)) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1.dpToPx()).apply {
                        topMargin = 4.dpToPx()
                        bottomMargin = 2.dpToPx()
                    })
                card.addView(TextView(activity).apply {
                    setText(R.string.ml_cal_filter_title)
                    textSize = 12f
                    setTextColor(secondary)
                    setPadding(10.dpToPx(), 6.dpToPx(), 10.dpToPx(), 4.dpToPx())
                })
            }
            calendars.forEach { cal ->
                toggleRow(View(activity).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(config.calendarColors[cal.id] ?: (cal.color or 0xFF000000.toInt()))
                    }
                }, cal.name, { cal.id !in config.hiddenCalendars }) {
                    updateConfig { c -> c.hiddenCalendars = if (cal.id in c.hiddenCalendars) c.hiddenCalendars - cal.id else c.hiddenCalendars + cal.id }
                }
            }
            val width = 230.dpToPx()
            android.widget.PopupWindow(card, width, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
                elevation = 8.dpToPx().toFloat()
                setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
                isOutsideTouchable = true
                showAsDropDown(anchor, anchor.width - width, 4.dpToPx())
            }
        }
    }

    // ---------------------------------------------------------------- todos

    /** Drop-down under the +: new event, new todo, the ToDo app. */
    private fun showMenu(anchor: View) {
        anchor.showDropdown(listOf(
            MenuEntry(activity.getString(R.string.ml_cal_open_todo)) { TodoActivity.open(activity) },
            MenuEntry(activity.getString(R.string.ml_cal_go_to_date)) { pickDate() },
            MenuEntry(activity.getString(R.string.ml_goal_title)) { GoalCounterDialog.show(activity, widgetId) { goalCounter.reload() } },
            MenuEntry(activity.getString(if (config.weekView) R.string.ml_cal_day_view else R.string.ml_cal_week_view)) { toggleWeek() },
            MenuEntry(activity.getString(R.string.ml_cal_settings)) { CalendarWidgetSettings.show(activity, this@CalendarWidgetView, scope) },
            MenuEntry(activity.getString(R.string.ml_garmin_title)) { showGarmin() },
        ))
    }

    /** The link with the Garmin watch app, as it stands now: to see where it stops when the watch gets nothing. */
    private fun showGarmin() {
        val bridge = app.olauncher.helper.GarminBridge
        val calendars = CalendarEvents.calendars(activity)
        val hidden = bridge.hiddenCalendars
        val settings = listOf(
            MenuEntry(
                activity.getString(R.string.ml_garmin_calendars),
                value = "${calendars.count { it.id !in hidden }}/${calendars.size}",
            ) {
                val checked = calendars.indices.filter { calendars[it].id !in hidden }.toSet()
                activity.showMultiSelectDialog(
                    activity.getString(R.string.ml_garmin_calendars), calendars.map { "${it.name} (${it.account})" }, checked,
                    activity.getString(R.string.ml_done)
                ) { selected ->
                    bridge.hiddenCalendars = calendars.indices.filter { it !in selected }.map { calendars[it].id }.toSet()
                    showGarmin()
                }
            },
            MenuEntry(activity.getString(R.string.ml_garmin_hide_past), checked = bridge.hidePast, onToggle = {
                bridge.hidePast = it
                true
            }),
            MenuEntry(activity.getString(R.string.ml_garmin_show_done), checked = bridge.showDone, onToggle = {
                bridge.showDone = it
                true
            }),
        )
        var first = true
        val status = bridge.status().map { (label, value) ->
            MenuEntry("$label: $value", section = if (first) activity.getString(R.string.ml_garmin_link) else null).also { first = false }
        }
        activity.showMenuDialog(activity.getString(R.string.ml_garmin_title),
            settings + status +
                MenuEntry(activity.getString(R.string.ml_garmin_retry)) {
                    bridge.retry()
                    postDelayed({ if (isAttachedToWindow) showGarmin() }, 1500)
                })
    }

    /** Jumps the widget to a day picked on a calendar (back to today as usual: double tap, or a touch outside). */
    private fun pickDate() {
        val night = (activity.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val theme = if (night) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        val c = java.util.Calendar.getInstance().apply { timeInMillis = CalendarEvents.dayStart(firstDay()) + 12 * 3_600_000L }
        android.app.DatePickerDialog(activity, theme, { _, y, m, d ->
            val picked = java.util.Calendar.getInstance().apply {
                clear()
                set(y, m, d, 12, 0, 0)
            }
            offset = CalendarEvents.julianDay(picked.timeInMillis) - CalendarEvents.julianDay(System.currentTimeMillis())
            reload()
        }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)).apply {
            datePicker.firstDayOfWeek = java.util.Calendar.MONDAY
        }.show()
    }

    /** Done todos go away: by setting, or with the header button on "only those to do". */
    private fun hidesDone() = config.todoDoneMode == CalendarWidgetConfig.TODO_DONE_HIDE ||
            config.todoFilter == CalendarWidgetConfig.TODO_HIDE_DONE

    private fun todoColor(category: Long) =
        TodoStore.category(activity, category)?.color?.or(0xFF000000.toInt())?.let { shown(it) } ?: ColorUtils.setAlphaComponent(primary, 0x80)

    /** The mark of a row's calendar or category: a bar as high as the row; in the rugged look a small light. */
    private fun addMark(row: LinearLayout, color: Int) {
        if (lcd) row.addView(View(activity).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                setStroke(1.dpToPx(), 0x70000000)
            }
        }, LinearLayout.LayoutParams(9.dpToPx(), 9.dpToPx()).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginEnd = 10.dpToPx()
        })
        else row.addView(View(activity).apply {
            background = GradientDrawable().apply {
                cornerRadius = 2.dpToPx().toFloat()
                setColor(color)
            }
        }, LinearLayout.LayoutParams(4.dpToPx(), ViewGroup.LayoutParams.MATCH_PARENT).apply { marginEnd = 10.dpToPx() })
    }

    /** Rugged look: the todo's tick is a small key, which stays down (lit) once done. */
    private fun tickKey(checked: Boolean, onCheck: () -> Unit) = ImageView(activity).apply {
        fun paint(on: Boolean) {
            background = if (on) RuggedDrawable(RuggedDrawable.Role.WELL, poly.accent, 0, 3.dpToPx().toFloat()) else key(cutDp = 3)
            scrollY = 0
            imageAlpha = if (on) 255 else 0
        }
        setImageResource(R.drawable.ic_m_check)
        setColorFilter(KEY_INK, PorterDuff.Mode.SRC_IN)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(3.dpToPx(), 3.dpToPx(), 3.dpToPx(), 3.dpToPx())
        isClickable = true
        contentDescription = activity.getString(if (checked) R.string.ml_todo_undo else R.string.ml_todo_done)
        paint(checked)
        setOnClickListener {
            paint(!checked)
            postDelayed({ onCheck() }, 200)
        }
    }

    /** The bar of the category, the circle to tick, the time, the title and how late it is. */
    private fun todoFrame(color: Int, checked: Boolean, onCheck: () -> Unit): Pair<LinearLayout, LinearLayout> {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 3.dpToPx(), 0, 3.dpToPx())
            isClickable = true
            isFocusable = true
        }
        addMark(row, color)
        val line = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val size = (config.text(CalendarText.TITLE).sizeSp * 1.15f).toInt().dpToPx()
        if (lcd) {
            val side = maxOf(size, 24.dpToPx())
            line.addView(tickKey(checked, onCheck), LinearLayout.LayoutParams(side, side).apply { marginEnd = 10.dpToPx() })
        } else line.addView(TodoCheckView(activity).apply {
            this.color = color
            this.checked = checked
            isClickable = true
            contentDescription = activity.getString(if (checked) R.string.ml_todo_undo else R.string.ml_todo_done)
            setOnClickListener {
                this.checked = !checked
                postDelayed({ onCheck() }, 200)
            }
        }, LinearLayout.LayoutParams(size, size).apply { marginEnd = 10.dpToPx() })
        row.addView(line, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // The tick takes the touches of the whole left end of the row, up to a finger's width: easier to hit, and
        // a touch meant for it doesn't open the todo instead
        line.getChildAt(0)?.let { tick ->
            row.post {
                if (row.height > 0) row.touchDelegate = android.view.TouchDelegate(
                    android.graphics.Rect(0, 0, line.left + tick.right + 12.dpToPx(), row.height), tick)
            }
        }
        return row to line
    }

    private fun todoRow(todo: Todo, lateDays: Int, now: Long): View {
        val (row, line) = todoFrame(todoColor(todo.category), false) { complete(todo) }
        row.setOnClickListener { TodoEditActivity.edit(activity, todo.id) }
        if (todo.time != NO_TIME) line.addView(text(CalendarText.TIME).apply {
            text = TodoLabels.time(activity, todo.time)
            maxLines = 1
            if (config.text(CalendarText.TIME).color == 0) alpha = 0.7f
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = 12.dpToPx() })
        line.addView(text(CalendarText.TITLE).apply {
            // A todo with a photo (e.g. from a screenshot shared to it) shows a small picture before its title
            text = if (todo.photo.isEmpty()) todo.title
            else TextUtils.concat(TodoSpans.icon(activity, R.drawable.ic_m_image, currentTextColor, textSize.toInt()), " ", todo.title)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val status = when {
            lateDays >= 0 -> if (tactical) activity.getString(R.string.ml_tactical_late) else TodoLabels.late(activity, lateDays)
            config.showStatus && todo.time != NO_TIME && todo.due == CalendarEvents.julianDay(now) ->
                (CalendarEvents.dayStart(todo.due) + todo.time * 60_000L - now).let { ms ->
                    if (tactical) countdown(ms, false) else activity.getString(R.string.ml_cal_in, duration(ms))
                }
            else -> null
        }
        status?.let {
            line.addView(text(CalendarText.STATUS).apply {
                text = it
                maxLines = 1
                if (lateDays >= 0) setTextColor(if (lcd) Skin.lcdAlert(activity) else if (skinned) Skin.palette(activity).alert else TODO_LATE_COLOR)
                else if (config.text(CalendarText.STATUS).color == 0) alpha = 0.7f
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = 8.dpToPx() })
        }
        return row
    }

    private fun doneRow(done: TodoDone): View {
        val (row, line) = todoFrame(todoColor(done.category), true) { undo(done) }
        row.setOnClickListener {
            if (TodoStore.get(activity, done.todoId) != null) TodoEditActivity.edit(activity, done.todoId) else TodoActivity.open(activity)
        }
        val hideMode = hidesDone()
        if (!hideMode && done.time != NO_TIME) line.addView(text(CalendarText.TIME).apply {
            text = TodoLabels.time(activity, done.time)
            maxLines = 1
            alpha = 0.5f
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = 12.dpToPx() })
        line.addView(text(CalendarText.TITLE).apply {
            text = done.title
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            alpha = 0.5f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (hideMode) line.addView(text(CalendarText.STATUS, Typeface.BOLD).apply {
            setText(R.string.ml_todo_undo)
            maxLines = 1
            setPadding(8.dpToPx(), 4.dpToPx(), 4.dpToPx(), 4.dpToPx())
            isClickable = true
            setOnClickListener { undo(done) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = 8.dpToPx() })
        return row
    }

    private fun complete(todo: Todo) {
        Haptics.confirm(this)
        val record = TodoStore.complete(activity, todo.id) ?: return
        if (hidesDone()) {
            undoable += record.at
            showEvents()
            handler.postDelayed({
                if (undoable.remove(record.at) && isAttachedToWindow) showEvents()
            }, UNDO_MS)
        }
    }

    private fun undo(done: TodoDone) {
        undoable.remove(done.at)
        TodoStore.undo(activity, done)
    }

    private fun dayLabel(day: Int): String {
        val today = CalendarEvents.julianDay(System.currentTimeMillis())
        return when (val d = day - today) {
            0 -> activity.getString(R.string.ml_cal_today)
            1 -> activity.getString(R.string.ml_cal_tomorrow)
            -1 -> activity.getString(R.string.ml_cal_yesterday)
            else -> if (config.days > 1)
                SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(Date(CalendarEvents.dayStart(day)))
                    .replaceFirstChar { it.titlecase(Locale.getDefault()) }
            else if (d > 0) activity.getString(R.string.ml_cal_in_days, d)
            else activity.getString(R.string.ml_cal_days_ago, -d)
        }
    }

    private fun eventRow(event: CalendarEvents.Event, day: Int, now: Long): View {
        val ongoing = !event.allDay && now >= event.begin && now < event.end
        val past = isPast(event, now)
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 3.dpToPx(), 0, 3.dpToPx())
            isClickable = true
            isFocusable = true
            setOnClickListener { CalendarEvents.openEvent(activity, event) }
            if (past && config.pastMode == CalendarWidgetConfig.PAST_DIM) alpha = 0.4f
        }
        addMark(row, event.color or 0xFF000000.toInt())

        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val line = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val extra = if (ongoing) Typeface.BOLD else Typeface.NORMAL
        line.addView(text(CalendarText.TIME, extra).apply {
            text = timeLabel(event, day)
            maxLines = 1
            if (config.text(CalendarText.TIME).color == 0) alpha = 0.7f
        })
        line.addView(text(CalendarText.TITLE, extra).apply {
            text = event.title.ifBlank { activity.getString(R.string.ml_cal_no_title) }
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 12.dpToPx() })
        statusLabel(event, now, ongoing, past)?.let { status ->
            line.addView(text(CalendarText.STATUS, extra).apply {
                text = status
                maxLines = 1
                if (config.text(CalendarText.STATUS).color == 0) alpha = 0.7f
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = 8.dpToPx() })
        }
        column.addView(line)
        if (ongoing && config.showProgress) {
            val fraction = (now - event.begin).toFloat() / (event.end - event.begin).coerceAtLeast(1)
            val fill = config.progressFill.takeIf { it != 0 } ?: ColorUtils.blendARGB(primary, 0xFF808080.toInt(), 0.6f)
            val track = config.progressTrack.takeIf { it != 0 } ?: primary
            column.addView(ProgressBarView(activity, fill, track, fraction), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 6.dpToPx()).apply {
                topMargin = 6.dpToPx(); bottomMargin = 4.dpToPx(); marginStart = 4.dpToPx()
            })
        }
        row.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    /** The clock app (alarms), else nothing. */
    /**
     * A bigger clock is shown just above (the simplified view): not the header's too, and in its place the filters
     * and the menu, so the right keeps only New event and New ToDo, quick to tell apart.
     */
    var hideClock = false
        set(value) {
            if (field == value) return
            field = value
            arrangeHeader()
            applyConfig()
        }

    /**
     * Rugged look, when the widget starts at the very top of the screen: the height taken there by the status bar and
     * the camera's hole. The clock's display goes up to a thin edge of the plate and keeps its content under them, so the hole is lost
     * in the dark glass.
     */
    var topInset = 0
        set(value) {
            if (field == value) return
            field = value
            applyTopInset()
        }

    private fun applyTopInset() {
        val inset = if (builtLcd) topInset else 0
        // A thin edge of the plate stays above the display, with its screws whole
        setPadding(12.dpToPx(), if (inset > 0) TOP_EDGE_DP.dpToPx() else 8.dpToPx(), 12.dpToPx(), 8.dpToPx())
        if (builtLcd) headGlass.setPadding(10.dpToPx(), 6.dpToPx() + (inset - (TOP_GAP_DP + TOP_EDGE_DP).dpToPx()).coerceAtLeast(0), 10.dpToPx(), 6.dpToPx())
    }

    /**
     * Rugged look: clock, date and week in a display, the buttons as keys next to it, or on a row of their own
     * under it when more than four show.
     */
    private fun arrangeInstrument(iconSize: Int) {
        (listOf<View>(clockText, dateText, weekText, infoText, headLines, headGlass, keyRow) + buttons).forEach { (it.parent as? ViewGroup)?.removeView(it) }
        val stacked = buttons.count { it.isVisible } > 4
        header.orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        headGlass.addView(clockText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = 12.dpToPx()
        })
        headLines.addView(dateText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        headLines.addView(weekText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = 3.dpToPx()
        })
        headGlass.addView(headLines, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headGlass.addView(infoText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = 8.dpToPx() })
        infoRoom = stacked
        updateInfo()
        if (stacked) {
            header.addView(headGlass, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            // No dead room between the keys: each view takes the touches up to the next one
            buttons.forEach { keyRow.addView(it, LinearLayout.LayoutParams(0, (42 + 2 * KEY_GAP_DP).dpToPx(), 1f)) }
            header.addView(keyRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (7 - KEY_GAP_DP).dpToPx(); bottomMargin = -KEY_GAP_DP.dpToPx()
            })
        } else {
            header.addView(headGlass, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (6 - KEY_GAP_DP).dpToPx() })
            buttons.forEach {
                header.addView(it, LinearLayout.LayoutParams(iconSize + (18 + 2 * KEY_GAP_DP).dpToPx(), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    topMargin = -KEY_GAP_DP.dpToPx(); bottomMargin = -KEY_GAP_DP.dpToPx()
                })
            }
        }
    }

    /** Clock, date, week, then the buttons on the right; without the clock the filters and the menu go first. */
    private fun arrangeHeader() {
        // Rugged look: applyConfig places the pieces (arrangeInstrument)
        if (builtLcd) return
        header.removeAllViews()
        val left = if (hideClock) listOf(calendarFilterButton, todoFilterButton, menuButton) else emptyList()
        left.forEach { header.addView(it) }
        if (!hideClock) header.addView(clockText)
        (dateText.layoutParams as? LinearLayout.LayoutParams)?.marginStart = if (hideClock) 6.dpToPx() else 0
        header.addView(dateText)
        header.addView(weekText)
        header.addView(headerSpacer, LinearLayout.LayoutParams(0, 1, 1f))
        buttons.filter { it !in left }.forEach { header.addView(it) }
    }

    /**
     * The long press adds instead of moving the widget (the simplified view, where it stays put):
     * on the hours of the week it starts a new event there, to drag into place; elsewhere it's the
     * menu of [showQuickAdd].
     */
    var quickAdd = false
        set(value) {
            field = value
            touch.claim = if (value) { x: Float, y: Float -> startDraft(x, y) } else null
        }

    private var draftHintShown = false

    private fun startDraft(rawX: Float, rawY: Float): Boolean {
        if (!config.weekView || !weekGrid.isAttachedToWindow) return false
        val pos = IntArray(2)
        weekGrid.getLocationOnScreen(pos)
        if (!weekGrid.beginDraft(rawX - pos[0], rawY - pos[1])) return false
        if (!draftHintShown) {
            draftHintShown = true
            activity.showToast(activity.getString(R.string.ml_ev_draft_hint), android.widget.Toast.LENGTH_LONG)
        }
        return true
    }

    /** The day under a point of the screen: a column of the week grid, the day of the list it is in, else the day shown. */
    fun dayAt(rawX: Float, rawY: Float): Int {
        val pos = IntArray(2)
        if (config.weekView && weekGrid.isAttachedToWindow) {
            weekGrid.getLocationOnScreen(pos)
            if (rawY >= pos[1]) weekGrid.dayAt(rawX - pos[0])?.let { return it }
            return firstDay()
        }
        var found = firstDay()
        for ((view, day) in dayTitles) {
            if (!view.isAttachedToWindow) continue
            view.getLocationOnScreen(pos)
            if (pos[1] <= rawY) found = day else break
        }
        return found
    }

    /** New event or new ToDo on the day under the long press (the simplified view, where the widget doesn't move). */
    fun showQuickAdd(rawX: Float, rawY: Float) {
        val day = dayAt(rawX, rawY)
        val today = CalendarEvents.julianDay(System.currentTimeMillis())
        activity.showMenuDialog(dayLabel(day), listOf(
            MenuEntry(activity.getString(R.string.ml_cal_new_event), icon = R.drawable.ic_cal_new_event) { CalendarEvents.addEvent(activity, day) },
            MenuEntry(activity.getString(R.string.ml_cal_new_todo), icon = R.drawable.ic_cal_new_todo) {
                TodoEditActivity.create(activity, maxOf(day, today))
            },
        ))
    }

    fun openClock() {
        try {
            activity.startActivity(android.content.Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS))
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /** All-day events are over once their last day is; timed ones at their end. */
    private fun isPast(event: CalendarEvents.Event, now: Long) =
        if (event.allDay) event.endDay < CalendarEvents.julianDay(now) else event.end <= now

    /** The times as seen on [day]: an event across midnight shows where it starts and where it ends. */
    private fun timeLabel(event: CalendarEvents.Event, day: Int): String {
        if (event.allDay) return if (tactical) "H24" else activity.getString(R.string.ml_cal_all_day)
        val format = android.text.format.DateFormat.getTimeFormat(activity)
        val begin = format.format(Date(event.begin))
        val end = format.format(Date(event.end))
        return when {
            event.startDay == event.endDay -> "$begin - $end"
            day <= event.startDay -> activity.getString(R.string.ml_cal_from, begin)
            day >= event.endDay -> activity.getString(R.string.ml_cal_until, end)
            else -> activity.getString(R.string.ml_cal_all_day)
        }
    }

    private fun statusLabel(event: CalendarEvents.Event, now: Long, ongoing: Boolean, past: Boolean): String? {
        if (!config.showStatus || event.allDay || past) return null
        if (tactical) return countdown(if (ongoing) event.end - now else event.begin - now, ongoing)
        return if (ongoing) activity.getString(R.string.ml_cal_left, duration(event.end - now))
        else activity.getString(R.string.ml_cal_in, duration(event.begin - now))
    }

    /** Tactical theme: "T−08:54" to the start, "+00:25" left of an event going on; days as "T−3G". */
    private fun countdown(ms: Long, ongoing: Boolean): String {
        val minutes = ((ms + 59_999) / 60_000).coerceAtLeast(1)
        val sign = if (ongoing) "+" else "T\u2212"
        if (minutes >= 24 * 60) return sign + activity.getString(R.string.ml_cal_days_short, ((minutes + 12 * 60) / (24 * 60)).toInt()).uppercase()
        return sign + String.format(java.util.Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60)
    }

    /** "29 min", "1h 59m", "3 g". */
    private fun duration(ms: Long): String {
        val minutes = ((ms + 59_999) / 60_000).coerceAtLeast(1)
        return when {
            minutes < 60 -> activity.getString(R.string.ml_cal_minutes, minutes.toInt())
            minutes < 24 * 60 -> if (minutes % 60 == 0L) activity.getString(R.string.ml_cal_hours, (minutes / 60).toInt())
            else activity.getString(R.string.ml_cal_hours_minutes, (minutes / 60).toInt(), (minutes % 60).toInt())
            else -> activity.getString(R.string.ml_cal_days_short, ((minutes + 12 * 60) / (24 * 60)).toInt())
        }
    }

    private fun text(t: CalendarText, extraStyle: Int = Typeface.NORMAL): TextView =
        TextView(activity, null, 0, R.style.TextSmall).also { styleText(it, t, extraStyle) }

    private fun styleText(view: TextView, t: CalendarText, extraStyle: Int = Typeface.NORMAL) {
        val s = config.text(t)
        val chosen = FontManager.typeface(activity, s.font)
        val base = chosen ?: (if (t == CalendarText.CLOCK) clockFace else bodyFace) ?: Typeface.DEFAULT
        // The looks' clock faces (stencil, thin) have one weight: no fake bold on them
        val style = if (chosen == null && t == CalendarText.CLOCK && clockFace != null) Typeface.NORMAL else s.style or extraStyle
        view.typeface = Typeface.create(base, style)
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, s.sizeSp.toFloat())
        view.setTextColor(if (s.color != 0) shown(s.color) else if (tactical && t == CalendarText.CLOCK) Skin.palette(activity).accent else primary)
        if (tactical && (t == CalendarText.HEADER || t == CalendarText.WEEK)) view.isAllCaps = true
        view.includeFontPadding = false
        applyShadow(view)
    }

    /** In transparent mode a soft halo behind the letters (dark behind light text, light behind dark) keeps them readable. */
    private fun applyShadow(view: TextView) {
        if (lcd || !config.transparent || config.transparentShadow == CalendarWidgetConfig.SHADOW_NONE) {
            view.setShadowLayer(0f, 0f, 0f, 0)
            return
        }
        val strong = config.transparentShadow == CalendarWidgetConfig.SHADOW_STRONG
        val light = ColorUtils.calculateLuminance(view.currentTextColor) > 0.5
        val base = if (light) Color.BLACK else Color.WHITE
        val color = ColorUtils.setAlphaComponent(base, if (strong) 0xF0 else 0xA0)
        val d = resources.displayMetrics.density
        view.setShadowLayer((if (strong) 6f else 4f) * d, 0f, d, color)
    }


    private fun iconButton(icon: Int, description: Int, onClick: (View) -> Unit) = ImageView(activity).apply {
        setImageResource(icon)
        contentDescription = activity.getString(description)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(8.dpToPx(), 6.dpToPx(), 8.dpToPx(), 6.dpToPx())
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick(it) }
    }

    /** Rounded bar: the elapsed part in [fill] (dimmed by default), the part left in [track]. */
    private class ProgressBarView(context: Context, private val fill: Int, private val track: Int, private val fraction: Float) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            val r = height / 2f
            val split = width * fraction.coerceIn(0f, 1f)
            paint.color = track
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            canvas.drawRoundRect(rect, r, r, paint)
            paint.color = fill
            canvas.save()
            canvas.clipRect(0f, 0f, split, height.toFloat())
            canvas.drawRoundRect(rect, r, r, paint)
            canvas.restore()
        }
    }

    companion object {
        const val KIND = "calendar"

        /** Any touch on a calendar widget (the detox home bar starts again). */
        var onTouched: (() -> Unit)? = null
        const val REQUEST_CALENDAR = 7110
        const val REQUEST_LOCATION = 7112
        private const val WEATHER_HOURS = 7
        private const val MAX_WEATHER_HOURS = 10
        /** Narrowest an hour of the weather row gets (time, icon, degrees). */
        private const val HOUR_MIN_DP = 36
        /** Rugged look: the room around each header key, inside its view. */
        private const val KEY_GAP_DP = 3
        /** At the top of the screen: the room left above the plate (the screen's round corners) and the plate's edge above its display. */
        const val TOP_GAP_DP = 3
        private const val TOP_EDGE_DP = 5
        /** What is drawn on a lit (accent) key. */
        private const val KEY_INK = 0xFF15130A.toInt()
        /** Room of the battery cell and its line. */
        private const val BATTERY_CELL_DP = 36
        private const val UNDO_MS = 4_000L
        private const val DARK_TEXT = 0xFF161616.toInt()
        private val FILTER_NAMES = listOf(R.string.ml_cal_todo_show_all, R.string.ml_cal_todo_hide_done, R.string.ml_cal_todo_hide_all)

        private val attached = mutableSetOf<CalendarWidgetView>()

        /** Every touch on home (from the activity): the widgets showing another day go back to today, unless touched themselves. */
        fun onHomeTouch(ev: MotionEvent) {
            if (ev.actionMasked != MotionEvent.ACTION_DOWN) return
            attached.toList().forEach { it.touchedAt(ev.rawX.toInt(), ev.rawY.toInt()) }
        }
    }
}
