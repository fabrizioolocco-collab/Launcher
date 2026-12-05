package app.olauncher.ui.calendar

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import app.olauncher.R
import app.olauncher.helper.CalendarEvents
import app.olauncher.helper.DESTRUCTIVE_COLOR
import app.olauncher.helper.MenuEntry
import app.olauncher.helper.PillSwitch
import app.olauncher.helper.dpToPx
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.hideKeyboard
import app.olauncher.helper.showMenuDialog
import app.olauncher.helper.showMultiSelectDialog
import app.olauncher.helper.showToast
import app.olauncher.ui.UiKit
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * New event, laid out like the iPhone's: cancel / add on top, then title and place, all day with
 * start and end, repetition (and until when), the calendar it goes to, the alert and the notes.
 * The event is written straight to the phone's calendars (and synced by its account as usual).
 */
class EventEditActivity : AppCompatActivity() {

    private var startDay = 0
    private var startMin = 0
    private var endDay = 0
    private var endMin = 0
    private var allDay = false
    private var repeat = 0
    /** Last day of the repetition (Julian); 0: forever. */
    private var until = 0
    private var calendarId = -1L
    /** Minutes before, for a timed event; -1: none. */
    private var alert = 15
    /** The same for an all-day one (counted from its midnight). */
    private var alertAllDay = -1

    private var primary = 0
    private var secondary = 0
    private var calendars: List<CalendarEvents.CalendarInfo> = emptyList()

    private lateinit var titleInput: EditText
    private lateinit var locationInput: EditText
    private lateinit var notesInput: EditText
    private lateinit var addButton: TextView
    private lateinit var allDaySwitch: PillSwitch
    private lateinit var startDate: TextView
    private lateinit var startTime: TextView
    private lateinit var endDate: TextView
    private lateinit var endTime: TextView
    private lateinit var repeatValue: TextView
    private lateinit var untilRow: View
    private lateinit var untilValue: TextView
    private lateinit var calendarValue: TextView
    private lateinit var alertValue: TextView

    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        primary = getColorFromAttr(R.attr.primaryColor)
        secondary = UiKit.secondary(this)
        val today = CalendarEvents.julianDay(System.currentTimeMillis())
        val state = savedInstanceState
        startDay = state?.getInt("sd") ?: intent.getIntExtra(EXTRA_DAY, today)
        startMin = state?.getInt("sm") ?: intent.getIntExtra(EXTRA_START, 9 * 60)
        endDay = state?.getInt("ed") ?: startDay
        endMin = state?.getInt("em") ?: intent.getIntExtra(EXTRA_END, startMin + 60)
        allDay = state?.getBoolean("ad") ?: false
        repeat = state?.getInt("rp") ?: 0
        until = state?.getInt("un") ?: 0
        calendarId = state?.getLong("cal") ?: prefs.getLong(PREF_CALENDAR, -1L)
        alert = state?.getInt("al") ?: prefs.getInt(PREF_ALERT, 15)
        alertAllDay = state?.getInt("ala") ?: -1
        normalize()
        setContentView(buildLayout())
        loadCalendars()
        render()
        if (state == null) titleInput.requestFocus()
        if (!CalendarEvents.hasPermission(this) || !CalendarEvents.canWrite(this)) askPermission()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("sd", startDay)
        outState.putInt("sm", startMin)
        outState.putInt("ed", endDay)
        outState.putInt("em", endMin)
        outState.putBoolean("ad", allDay)
        outState.putInt("rp", repeat)
        outState.putInt("un", until)
        outState.putLong("cal", calendarId)
        outState.putInt("al", alert)
        outState.putInt("ala", alertAllDay)
        super.onSaveInstanceState(outState)
    }

    /** 24:00 is 0:00 of the day after. */
    private fun normalize() {
        if (startMin >= 1440) {
            startDay += startMin / 1440
            startMin %= 1440
        }
        if (endMin >= 1440) {
            endDay += endMin / 1440
            endMin %= 1440
        }
    }

    private fun askPermission() =
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), REQUEST_CALENDAR)

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_CALENDAR) return
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            loadCalendars()
            render()
        } else showToast(R.string.ml_ev_permission)
    }

    private fun loadCalendars() {
        calendars = CalendarEvents.writableCalendars(this)
        if (calendars.none { it.id == calendarId }) {
            // The one in use (with the most events around today), else the account's own (named like
            // the account), else the first
            val shown = offered().filter { it.visible }.ifEmpty { offered() }
            calendarId = CalendarEvents.busiestCalendar(this, shown.map { it.id }.toSet())
                ?: (shown.firstOrNull { it.name.equals(it.account, ignoreCase = true) } ?: shown.firstOrNull())?.id ?: -1L
        }
    }

    // ---------------------------------------------------------------- layout

    private fun buildLayout(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(0, bars.top + 6.dpToPx(), 0, bars.bottom)
            insets
        }

        // Cancel, the title, add
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8.dpToPx(), 0, 8.dpToPx(), 0)
        }
        bar.addView(barButton(R.string.ml_cancel, bold = false) { finish() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 48.dpToPx()))
        bar.addView(TextView(this, null, 0, R.style.TextMedium).apply {
            setText(R.string.ml_cal_new_event)
            textSize = 18f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addButton = barButton(R.string.ml_ev_add, bold = true) { save() }
        bar.addView(addButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 48.dpToPx()))
        root.addView(bar, matchWrap())

        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dpToPx(), 8.dpToPx(), 16.dpToPx(), 32.dpToPx())
        }

        // Title and place
        titleInput = input(R.string.ml_ev_title, multiLine = false)
        titleInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = renderAdd()
        })
        locationInput = input(R.string.ml_ev_location, multiLine = false)
        form.addView(card(titleInput, locationInput))

        // All day, start, end
        allDaySwitch = PillSwitch(this).apply {
            checked = allDay
            onChange = {
                allDay = it
                render()
            }
        }
        val allDayRow = row(R.string.ml_cal_all_day) { allDaySwitch.toggle() }
        allDayRow.addView(allDaySwitch, LinearLayout.LayoutParams(46.dpToPx(), 28.dpToPx()))
        startDate = chip { pickDate(startDay) { setStart(it, startMin) } }
        startTime = chip { pickTime(startMin) { setStart(startDay, it) } }
        endDate = chip { pickDate(endDay) { setEnd(it, endMin) } }
        endTime = chip { pickTime(endMin) { setEnd(endDay, it) } }
        val startRow = row(R.string.ml_ev_starts, null)
        startRow.addView(startDate)
        startRow.addView(startTime, chipGap())
        val endRow = row(R.string.ml_ev_ends, null)
        endRow.addView(endDate)
        endRow.addView(endTime, chipGap())
        form.addView(card(allDayRow, startRow, endRow))

        // Repetition
        val repeatRow = row(R.string.ml_todo_repeat) { pickRepeat() }
        repeatValue = value()
        repeatRow.addView(repeatValue)
        val untilBox = row(R.string.ml_ev_until) { pickUntil() }
        untilValue = value()
        untilBox.addView(untilValue)
        untilRow = untilBox
        form.addView(card(repeatRow, untilBox))

        // Calendar
        val calendarRow = row(R.string.ml_ev_calendar) { pickCalendar() }
        calendarValue = value()
        calendarRow.addView(calendarValue)
        form.addView(card(calendarRow))

        // Alert
        val alertRow = row(R.string.ml_ev_alert) { pickAlert() }
        alertValue = value()
        alertRow.addView(alertValue)
        form.addView(card(alertRow))

        // Notes
        notesInput = input(R.string.ml_ev_notes, multiLine = true)
        form.addView(card(notesInput))

        root.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(form)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun chipGap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = 8.dpToPx() }

    private fun barButton(text: Int, bold: Boolean, onClick: () -> Unit) = TextView(this, null, 0, R.style.TextMedium).apply {
        setText(text)
        textSize = 17f
        gravity = Gravity.CENTER
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(12.dpToPx(), 0, 12.dpToPx(), 0)
        background = UiKit.roundRipple(this@EventEditActivity)
        isClickable = true
        setOnClickListener { onClick() }
    }

    /** A rounded group of rows, a thin line between them. */
    private fun card(vararg rows: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = UiKit.border(this@EventEditActivity, 14, ColorUtils.setAlphaComponent(primary, 0x0A))
        layoutParams = matchWrap().apply { topMargin = 16.dpToPx() }
        rows.forEachIndexed { i, row ->
            if (i > 0) addView(View(this@EventEditActivity).apply {
                setBackgroundColor(UiKit.line(this@EventEditActivity))
                // Hidden with the row under it
                tag = row
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = 16.dpToPx() })
            addView(row, matchWrap())
        }
    }

    private fun row(label: Int, onClick: (() -> Unit)?) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = 52.dpToPx()
        setPadding(16.dpToPx(), 6.dpToPx(), 12.dpToPx(), 6.dpToPx())
        addView(TextView(this@EventEditActivity, null, 0, R.style.TextMedium).apply {
            setText(label)
            textSize = 17f
            maxLines = 1
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 10.dpToPx() })
        if (onClick != null) {
            isClickable = true
            setOnClickListener {
                titleInput.hideKeyboard()
                onClick()
            }
        }
    }

    /** The value of a row, on its right. */
    private fun value() = TextView(this, null, 0, R.style.TextMedium).apply {
        textSize = 17f
        setTextColor(secondary)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.END
        maxWidth = 210.dpToPx()
        setPadding(0, 0, 4.dpToPx(), 0)
    }

    /** A date or a time in a small box, tapped to change it. */
    private fun chip(onClick: () -> Unit) = TextView(this, null, 0, R.style.TextMedium).apply {
        textSize = 16f
        maxLines = 1
        setPadding(10.dpToPx(), 7.dpToPx(), 10.dpToPx(), 7.dpToPx())
        background = GradientDrawable().apply {
            cornerRadius = 8.dpToPx().toFloat()
            setColor(ColorUtils.setAlphaComponent(primary, 0x18))
        }
        isClickable = true
        setOnClickListener {
            titleInput.hideKeyboard()
            onClick()
        }
    }

    private fun input(hint: Int, multiLine: Boolean) = EditText(this).apply {
        setHint(hint)
        textSize = 17f
        setTextColor(primary)
        setHintTextColor(ColorUtils.setAlphaComponent(primary, 0x70))
        background = null
        setPadding(16.dpToPx(), 14.dpToPx(), 16.dpToPx(), 14.dpToPx())
        if (multiLine) {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
        } else {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 1
        }
    }

    // ---------------------------------------------------------------- state

    private fun millis(day: Int, minute: Int) = Calendar.getInstance().apply {
        timeInMillis = CalendarEvents.dayStart(day)
        set(Calendar.HOUR_OF_DAY, minute / 60)
        set(Calendar.MINUTE, minute % 60)
    }.timeInMillis

    /** The end is not before the start (the same moment is fine; whole days when all day). */
    private fun endValid() = if (allDay) endDay >= startDay else endDay > startDay || (endDay == startDay && endMin >= startMin)

    /** Moving the start moves the end with it: the event keeps its length. */
    private fun setStart(day: Int, minute: Int) {
        val length = (endDay - startDay) * 1440 + (endMin - startMin)
        startDay = day
        startMin = minute
        if (length >= 0) {
            val end = startMin + length
            endDay = startDay + end / 1440
            endMin = end % 1440
        }
        if (until != 0 && until < startDay) until = 0
        render()
    }

    private fun setEnd(day: Int, minute: Int) {
        endDay = day
        endMin = minute
        render()
    }

    private fun dateLabel(day: Int): String {
        val sameYear = Calendar.getInstance().apply { timeInMillis = CalendarEvents.dayStart(day) + 12 * 3_600_000L }.get(Calendar.YEAR) ==
                Calendar.getInstance().get(Calendar.YEAR)
        return SimpleDateFormat(if (sameYear) "EEE d MMM" else "d MMM yyyy", Locale.getDefault()).format(Date(CalendarEvents.dayStart(day) + 12 * 3_600_000L))
    }

    private fun timeLabel(minute: Int) = android.text.format.DateFormat.getTimeFormat(this).format(Date(millis(startDay, minute)))

    private fun renderAdd() {
        val ready = titleInput.text.isNotBlank()
        addButton.isEnabled = ready
        addButton.alpha = if (ready) 1f else 0.35f
    }

    private fun render() {
        renderAdd()
        if (allDaySwitch.checked != allDay) allDaySwitch.checked = allDay
        startDate.text = dateLabel(startDay)
        endDate.text = dateLabel(endDay)
        startTime.text = timeLabel(startMin)
        endTime.text = timeLabel(endMin)
        startTime.isVisible = !allDay
        endTime.isVisible = !allDay
        // An end before the start: struck through in red, like on the iPhone
        val wrong = !endValid()
        listOf(endDate, endTime).forEach {
            it.setTextColor(if (wrong) DESTRUCTIVE_COLOR else primary)
            it.paintFlags = if (wrong) it.paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG else it.paintFlags and android.graphics.Paint.STRIKE_THRU_TEXT_FLAG.inv()
        }
        repeatValue.setText(REPEAT_NAMES[repeat])
        untilRow.isVisible = repeat != 0
        (untilRow.parent as? ViewGroup)?.let { group ->
            for (i in 0 until group.childCount) group.getChildAt(i).let { if (it.tag === untilRow) it.isVisible = repeat != 0 }
        }
        untilValue.text = if (until == 0) getString(R.string.ml_todo_repeat_never) else dateLabel(until)
        val calendar = calendars.firstOrNull { it.id == calendarId }
        calendarValue.text = calendar?.name ?: getString(R.string.ml_ev_no_calendar)
        calendarValue.setCompoundDrawablesRelative(calendar?.let { dot(it.color) }, null, null, null)
        calendarValue.compoundDrawablePadding = 8.dpToPx()
        alertValue.text = alertLabel(if (allDay) alertAllDay else alert)
    }

    private fun dot(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color or 0xFF000000.toInt())
        setBounds(0, 0, 10.dpToPx(), 10.dpToPx())
    }

    private fun alertLabel(minutes: Int): String = when {
        minutes < 0 -> getString(R.string.ml_todo_alert_none)
        allDay -> resources.getQuantityString(R.plurals.ml_ev_alert_days_before, (minutes + 540) / 1440, (minutes + 540) / 1440)
        minutes == 0 -> getString(R.string.ml_ev_alert_at_time)
        minutes % 1440 == 0 -> resources.getQuantityString(R.plurals.ml_ev_alert_days, minutes / 1440, minutes / 1440)
        minutes % 60 == 0 -> resources.getQuantityString(R.plurals.ml_ev_alert_hours, minutes / 60, minutes / 60)
        else -> getString(R.string.ml_ev_alert_minutes, minutes)
    }

    // ---------------------------------------------------------------- choices

    private fun mark(selected: Boolean) = if (selected) R.drawable.ic_m_check else 0

    private fun pickerTheme() =
        if ((resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)
            android.R.style.Theme_DeviceDefault_Dialog_Alert
        else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert

    private fun pickDate(initial: Int, onPick: (Int) -> Unit) {
        val c = Calendar.getInstance().apply { timeInMillis = CalendarEvents.dayStart(initial) + 12 * 3_600_000L }
        DatePickerDialog(this, pickerTheme(), { _, y, m, d ->
            val picked = Calendar.getInstance().apply {
                clear()
                set(y, m, d, 12, 0, 0)
            }
            onPick(CalendarEvents.julianDay(picked.timeInMillis))
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).apply {
            datePicker.firstDayOfWeek = Calendar.MONDAY
        }.show()
    }

    private fun pickTime(initial: Int, onPick: (Int) -> Unit) {
        TimePickerDialog(this, pickerTheme(), { _, h, m -> onPick(h * 60 + m) }, initial / 60, initial % 60, android.text.format.DateFormat.is24HourFormat(this)).show()
    }

    private fun pickRepeat() {
        showMenuDialog(getString(R.string.ml_todo_repeat), REPEAT_NAMES.mapIndexed { i, name ->
            MenuEntry(getString(name), icon = mark(repeat == i)) {
                repeat = i
                if (i == 0) until = 0
                render()
            }
        })
    }

    private fun pickUntil() {
        showMenuDialog(getString(R.string.ml_ev_until), listOf(
            MenuEntry(getString(R.string.ml_todo_repeat_never), icon = mark(until == 0)) {
                until = 0
                render()
            },
            MenuEntry(getString(R.string.ml_ev_until_date), icon = mark(until != 0)) {
                pickDate(if (until != 0) until else startDay + 30) {
                    until = maxOf(it, startDay)
                    render()
                }
            },
        ))
    }

    /** The calendars left out of the choice (by id), as chosen from the list itself. */
    private fun hidden(): Set<Long> =
        prefs.getStringSet(PREF_HIDDEN, emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()

    /** The calendars to choose from: all but the ones left out (all of them, if none would be left). */
    private fun offered(): List<CalendarEvents.CalendarInfo> {
        val hidden = hidden()
        return calendars.filter { it.id !in hidden }.ifEmpty { calendars }
    }

    /** Which calendars the choice offers: the ones unchecked are no longer listed. */
    private fun chooseOffered() {
        val hidden = hidden()
        val labels = calendars.map { "${it.name} (${it.account})" }
        val checked = calendars.indices.filter { calendars[it].id !in hidden }.toSet()
        showMultiSelectDialog(getString(R.string.ml_ev_calendars_shown), labels, checked, getString(R.string.ml_done)) { selected ->
            // None checked: all of them again
            val out = if (selected.isEmpty()) emptySet() else calendars.indices.filter { it !in selected }.map { calendars[it].id.toString() }.toSet()
            prefs.edit().putStringSet(PREF_HIDDEN, out).apply()
            // The one in use was left out: the usual choice among the others
            if (offered().none { it.id == calendarId }) {
                calendarId = -1L
                loadCalendars()
                render()
            }
            pickCalendar()
        }
    }

    private fun pickCalendar() {
        if (calendars.isEmpty()) {
            if (!CalendarEvents.hasPermission(this) || !CalendarEvents.canWrite(this)) askPermission()
            else showToast(R.string.ml_ev_no_calendar)
            return
        }
        var account: String? = null
        val entries = offered().map { c ->
            val section = c.account.takeIf { it != account }
            account = c.account
            MenuEntry(c.name, section = section, icon = mark(c.id == calendarId), dot = c.color or 0xFF000000.toInt()) {
                calendarId = c.id
                render()
            }
        }
        val more = if (calendars.size < 2) emptyList() else listOf(
            MenuEntry(getString(R.string.ml_ev_calendars_shown), section = "", value = "${offered().size}/${calendars.size}") { chooseOffered() }
        )
        showMenuDialog(getString(R.string.ml_ev_calendar), entries + more)
    }

    private fun pickAlert() {
        val current = if (allDay) alertAllDay else alert
        val options = if (allDay) ALERTS_ALL_DAY else ALERTS
        showMenuDialog(getString(R.string.ml_ev_alert), (if (current in options) options else options + current).map { minutes ->
            MenuEntry(alertLabel(minutes), icon = mark(current == minutes)) {
                if (allDay) alertAllDay = minutes else alert = minutes
                render()
            }
        })
    }

    // ---------------------------------------------------------------- saving

    private fun rrule(): String {
        val base = when (repeat) {
            1 -> "FREQ=DAILY"
            2 -> "FREQ=WEEKLY"
            3 -> "FREQ=WEEKLY;INTERVAL=2"
            4 -> "FREQ=MONTHLY"
            5 -> "FREQ=YEARLY"
            else -> return ""
        }
        if (until == 0) return base
        // Up to the end of that day: as a date for whole days, in UTC otherwise
        val utc = TimeZone.getTimeZone("UTC")
        return base + ";UNTIL=" + if (allDay) SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = utc }.format(Date(CalendarEvents.utcDay(until)))
        else SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).apply { timeZone = utc }.format(Date(CalendarEvents.dayStart(until + 1) - 1000))
    }

    private fun save() {
        titleInput.hideKeyboard()
        val title = titleInput.text.toString().trim()
        if (title.isEmpty()) return
        if (!CalendarEvents.hasPermission(this) || !CalendarEvents.canWrite(this)) {
            askPermission()
            return
        }
        if (!endValid()) {
            showToast(R.string.ml_ev_end_before)
            return
        }
        if (calendars.none { it.id == calendarId }) {
            showToast(R.string.ml_ev_no_calendar)
            return
        }
        val begin = if (allDay) CalendarEvents.utcDay(startDay) else millis(startDay, startMin)
        val end = if (allDay) CalendarEvents.utcDay(endDay + 1) else millis(endDay, endMin)
        val id = CalendarEvents.insertEvent(
            this, calendarId, title, locationInput.text.toString().trim(), notesInput.text.toString().trim(),
            begin, end, allDay, rrule(), if (allDay) alertAllDay else alert,
        )
        if (id == null) {
            showToast(getString(R.string.ml_ev_failed) + "\n" + CalendarEvents.lastInsertError, android.widget.Toast.LENGTH_LONG)
            return
        }
        prefs.edit().putLong(PREF_CALENDAR, calendarId).also { if (!allDay) it.putInt(PREF_ALERT, alert) }.apply()
        // With the calendar it went to: an event that doesn't show is in one the widget doesn't
        showToast(getString(R.string.ml_ev_added) + ": " + calendars.firstOrNull { it.id == calendarId }?.let { "${it.name} (${it.account})" }.orEmpty(), android.widget.Toast.LENGTH_LONG)
        finish()
    }

    companion object {
        private const val EXTRA_DAY = "event_day"
        private const val EXTRA_START = "event_start"
        private const val EXTRA_END = "event_end"
        private const val PREFS = "event_edit"
        // "calendar" was the first choice made without looking at which one is in use
        private const val PREF_CALENDAR = "calendar2"
        private const val PREF_ALERT = "alert"
        private const val PREF_HIDDEN = "hidden_calendars"
        private const val REQUEST_CALENDAR = 7130
        private val REPEAT_NAMES = listOf(
            R.string.ml_todo_repeat_never, R.string.ml_todo_repeat_daily, R.string.ml_todo_repeat_weekly,
            R.string.ml_ev_repeat_2weeks, R.string.ml_todo_repeat_monthly, R.string.ml_todo_repeat_yearly,
        )
        private val ALERTS = listOf(-1, 0, 5, 10, 15, 30, 60, 120, 1440, 2880)
        /** Whole days: at 9:00 of the day before, of two days before, of a week before (minutes before midnight). */
        private val ALERTS_ALL_DAY = listOf(-1, 900, 2340, 9540)

        /** A new event on [day] from [startMin] to [endMin] (minutes from midnight; 1440 and over: the day after). */
        fun create(context: Context, day: Int, startMin: Int, endMin: Int) {
            context.startActivity(
                Intent(context, EventEditActivity::class.java).putExtra(EXTRA_DAY, day).putExtra(EXTRA_START, startMin).putExtra(EXTRA_END, endMin)
            )
        }
    }
}
