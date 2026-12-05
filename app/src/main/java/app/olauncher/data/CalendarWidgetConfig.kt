package app.olauncher.data

import android.content.Context
import android.graphics.Typeface
import androidx.core.content.edit
import app.olauncher.ui.widgets.WeekGridView
import org.json.JSONArray
import org.json.JSONObject

/** The texts of the calendar widget, each with its own font, size, style and color. */
enum class CalendarText(val key: String, val defaultSize: Int, val defaultStyle: Int) {
    CLOCK("ck", 18, Typeface.BOLD),
    HEADER("hd", 18, Typeface.BOLD),
    WEEK("wk", 14, Typeface.BOLD),
    DAY("dy", 14, Typeface.BOLD),
    TIME("tm", 15, Typeface.NORMAL),
    TITLE("tt", 17, Typeface.NORMAL),
    STATUS("st", 13, Typeface.ITALIC),
}

/** [font] is a FontManager id ("" = default), [color] 0 = the theme's text color. */
data class CalendarTextStyle(
    var font: String = "",
    var sizeSp: Int,
    var style: Int,
    var color: Int = 0,
)

/** Settings of one calendar widget on home. */
class CalendarWidgetConfig {
    /** Calendar ids to show; empty = every calendar visible in the calendar app. */
    var calendars: Set<Long> = emptySet()
    /** Color chosen for a calendar's events, by calendar id (missing = the calendar's own color). */
    var calendarColors: Map<Long, Int> = emptyMap()
    /** Calendars that the filter button in the header can hide and show again (none: no button). */
    var quickCalendars: Set<Long> = emptySet()
    /** Of [quickCalendars], those hidden from the widget for now. */
    var hiddenCalendars: Set<Long> = emptySet()
    /** Events of [calendarId] are hidden with the filter button. */
    fun hides(calendarId: Long) = calendarId in hiddenCalendars && calendarId in quickCalendars
    val filtering get() = hiddenCalendars.any { it in quickCalendars }
    var pastMode = PAST_DIM
    /** How past events looked before the filter button hid them, to go back to it. */
    var shownPastMode = PAST_DIM
    /** Days listed from the selected one (1 = only that day). */
    var days = 1
    var showHeader = true
    /** Week number (ISO) next to the date. */
    var showWeek = true
    /** The whole week as a grid of hours instead of the list of the day. */
    var weekView = false
    /** How stretched the hours of the week grid are (pinch); 1: the grid fills the widget exactly. */
    var weekZoom = 1f
    /** Hours of the week grid, from / to (e.g. 5-23); -1: automatic (8-20, widened to the week's events). */
    var weekFrom = -1
    var weekTo = -1
    /** Current time before the date. */
    var showClock = true
    /** "SAB 17 OTT" instead of "SABATO, 17 OTTOBRE". */
    var shortDate = false
    /** Progress bar colors: the elapsed part and the rest (0 = default). */
    var progressFill = 0
    var progressTrack = 0
    /** Swipe left / right on the widget for the next / previous day. */
    var swipeDays = true
    /** Previous / next day buttons in the header. */
    var showArrows = false
    var showProgress = true
    var showStatus = true
    var showAllDay = true
    var showDeclined = false
    /** Background opacity in percent (0 = none). */
    var background = 0
    /** A card behind the widget: the cards' color with a thin border. */
    var card = true
    /** No card nor background: the texts straight on the wallpaper, like on the lock screen. */
    var transparent = false
    /** Text color in [transparent] mode: white, dark, or the theme's. */
    var transparentText = TEXT_WHITE
    /** Shadow behind the texts in [transparent] mode, to read them on any wallpaper. */
    var transparentShadow = SHADOW_SOFT
    /** In the simplified view the calendar stays open under the clock instead of hiding until the clock is tapped. */
    var essentialAlwaysOpen = false
    /** The next hours' weather under the header (opens the Weather app). */
    var showWeather = true
    /** The battery as the first cell of the weather row. */
    var showBattery = true
    /** The ToDos of the launcher's ToDo app in the widget: all, only those to do, none (button in the header). */
    var todoFilter = TODO_SHOW_ALL
    val showTodos get() = todoFilter != TODO_HIDE_ALL
    var todoPlace = TODO_MIXED
    var todoDoneMode = TODO_DONE_STRIKE
    /** ToDo categories to show; empty = all (and the todos without a category). */
    var todoCategories: Set<Long> = emptySet()
    /** What is playing (music, podcasts...) at the bottom, while an app plays; jumps back / forward in seconds. */
    var showPlayer = true
    var skipBack = 10
    var skipForward = 30
    val texts: MutableMap<CalendarText, CalendarTextStyle> =
        CalendarText.entries.associateWith { CalendarTextStyle(sizeSp = it.defaultSize, style = it.defaultStyle) }.toMutableMap()

    fun text(t: CalendarText): CalendarTextStyle = texts.getValue(t)

    fun toJson(): JSONObject = JSONObject()
        .put("cal", JSONArray(calendars.toList()))
        .put("cc", JSONObject().also { o -> calendarColors.forEach { (id, color) -> o.put(id.toString(), color) } })
        .put("qc", JSONArray(quickCalendars.toList()))
        .put("hc", JSONArray(hiddenCalendars.toList()))
        .put("past", pastMode)
        .put("psm", shownPastMode)
        .put("days", days)
        .put("hdr", showHeader)
        .put("wk", showWeek)
        .put("wv", weekView)
        .put("wz2", weekZoom.toDouble())
        .put("wf", weekFrom)
        .put("wt", weekTo)
        .put("clk", showClock)
        .put("sd", shortDate)
        .put("pf", progressFill)
        .put("pt", progressTrack)
        .put("swp", swipeDays)
        .put("arr", showArrows)
        .put("prg", showProgress)
        .put("sts", showStatus)
        .put("all", showAllDay)
        .put("dec", showDeclined)
        .put("bg", background)
        .put("card", card)
        .put("tr", transparent)
        .put("trc", transparentText)
        .put("trs", transparentShadow)
        .put("eao", essentialAlwaysOpen)
        .put("wx", showWeather)
        .put("bat", showBattery)
        .put("tdf", todoFilter)
        .put("tdp", todoPlace)
        .put("tdd", todoDoneMode)
        .put("tdc", JSONArray(todoCategories.toList()))
        .put("mp", showPlayer)
        .put("mpb", skipBack)
        .put("mpf", skipForward)
        .put("txt", JSONObject().also { o ->
            texts.forEach { (t, s) ->
                o.put(t.key, JSONObject().put("f", s.font).put("s", s.sizeSp).put("y", s.style).put("c", s.color))
            }
        })

    companion object {
        const val PAST_SHOW = 0
        const val PAST_DIM = 1
        const val PAST_HIDE = 2

        const val TODO_SHOW_ALL = 0
        const val TODO_HIDE_DONE = 1
        const val TODO_HIDE_ALL = 2

        /** ToDos in their own block under the events, among them by time, or above them. */
        const val TODO_BELOW = 0
        const val TODO_MIXED = 1
        const val TODO_ABOVE = 2

        /** A todo done stays crossed out until the end of the day, or goes at once (with an undo). */
        const val TODO_DONE_STRIKE = 0
        const val TODO_DONE_HIDE = 1

        const val TEXT_WHITE = 0
        const val TEXT_DARK = 1
        const val TEXT_THEME = 2

        const val SHADOW_SOFT = 0
        const val SHADOW_STRONG = 1
        const val SHADOW_NONE = 2

        private fun longs(o: JSONObject, key: String): Set<Long> {
            val a = o.optJSONArray(key) ?: return emptySet()
            return (0 until a.length()).map { a.getLong(it) }.toSet()
        }

        fun fromJson(o: JSONObject): CalendarWidgetConfig = CalendarWidgetConfig().apply {
            val cal = o.optJSONArray("cal")
            calendars = if (cal == null) emptySet() else (0 until cal.length()).map { cal.getLong(it) }.toSet()
            val cc = o.optJSONObject("cc")
            calendarColors = cc?.keys()?.asSequence()?.mapNotNull { k -> k.toLongOrNull()?.let { it to cc.getInt(k) } }?.toMap().orEmpty()
            quickCalendars = longs(o, "qc")
            hiddenCalendars = longs(o, "hc")
            pastMode = o.optInt("past", PAST_DIM)
            shownPastMode = o.optInt("psm", PAST_DIM).takeIf { it != PAST_HIDE } ?: PAST_DIM
            days = o.optInt("days", 1).coerceIn(1, 14)
            showHeader = o.optBoolean("hdr", true)
            showWeek = o.optBoolean("wk", true)
            weekView = o.optBoolean("wv", false)
            weekZoom = o.optDouble("wz2", 1.0).toFloat().coerceIn(WeekGridView.MIN_ZOOM, WeekGridView.MAX_ZOOM)
            weekFrom = o.optInt("wf", -1).coerceIn(-1, 23)
            weekTo = o.optInt("wt", -1).coerceIn(-1, 24)
            if (weekFrom < 0 || weekTo <= weekFrom) { weekFrom = -1; weekTo = -1 }
            showClock = o.optBoolean("clk", true)
            shortDate = o.optBoolean("sd", false)
            progressFill = o.optInt("pf", 0)
            progressTrack = o.optInt("pt", 0)
            swipeDays = o.optBoolean("swp", true)
            showArrows = o.optBoolean("arr", false)
            showProgress = o.optBoolean("prg", true)
            showStatus = o.optBoolean("sts", true)
            showAllDay = o.optBoolean("all", true)
            showDeclined = o.optBoolean("dec", false)
            background = o.optInt("bg", 0)
            card = o.optBoolean("card", true)
            transparent = o.optBoolean("tr", false)
            transparentText = o.optInt("trc", TEXT_WHITE).coerceIn(0, 2)
            transparentShadow = o.optInt("trs", SHADOW_SOFT).coerceIn(0, 2)
            essentialAlwaysOpen = o.optBoolean("eao", false)
            showWeather = o.optBoolean("wx", true)
            showBattery = o.optBoolean("bat", true)
            todoFilter = o.optInt("tdf", if (o.optBoolean("td", true)) TODO_SHOW_ALL else TODO_HIDE_ALL).coerceIn(0, 2)
            todoPlace = o.optInt("tdp", TODO_MIXED).coerceIn(0, 2)
            todoDoneMode = o.optInt("tdd", TODO_DONE_STRIKE).coerceIn(0, 1)
            val tdc = o.optJSONArray("tdc")
            todoCategories = if (tdc == null) emptySet() else (0 until tdc.length()).map { tdc.getLong(it) }.toSet()
            showPlayer = o.optBoolean("mp", true)
            skipBack = o.optInt("mpb", 10).coerceIn(1, 600)
            skipForward = o.optInt("mpf", 30).coerceIn(1, 600)
            val txt = o.optJSONObject("txt")
            CalendarText.entries.forEach { t ->
                val s = txt?.optJSONObject(t.key) ?: return@forEach
                texts[t] = CalendarTextStyle(
                    font = s.optString("f"),
                    sizeSp = s.optInt("s", t.defaultSize),
                    style = s.optInt("y", t.defaultStyle),
                    color = s.optInt("c", 0),
                )
            }
        }
    }
}

/** Stores each calendar widget's settings by its (negative) id. */
class CalendarWidgetRepository(context: Context) {
    private val prefs = context.getSharedPreferences("app.minimalauncher.calendar", Context.MODE_PRIVATE)

    fun load(id: Int): CalendarWidgetConfig = try {
        prefs.getString("w$id", null)?.let { CalendarWidgetConfig.fromJson(JSONObject(it)) } ?: CalendarWidgetConfig()
    } catch (e: Exception) {
        e.printStackTrace()
        CalendarWidgetConfig()
    }

    fun save(id: Int, config: CalendarWidgetConfig) = prefs.edit { putString("w$id", config.toJson().toString()) }

    fun delete(id: Int) = prefs.edit { remove("w$id") }
}
