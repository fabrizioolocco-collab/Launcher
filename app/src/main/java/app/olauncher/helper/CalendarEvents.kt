package app.olauncher.helper

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import app.olauncher.data.CalendarWidgetConfig
import java.util.Calendar
import java.util.TimeZone

/** Reads the phone's calendars and events (Calendar Provider) and opens them in the calendar app. */
object CalendarEvents {

    class CalendarInfo(val id: Long, val name: String, val account: String, val color: Int, val visible: Boolean)

    /** One occurrence of an event; [startDay]..[endDay] are the local Julian days it covers. */
    class Event(
        val id: Long,
        val title: String,
        val begin: Long,
        val end: Long,
        val allDay: Boolean,
        val color: Int,
        val calendarId: Long,
        val startDay: Int,
        val endDay: Int,
        val location: String = "",
    )

    private const val DAY_MS = 86_400_000L
    private const val EPOCH_JULIAN_DAY = 2440588

    fun hasPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Local Julian day of [millis]. */
    fun julianDay(millis: Long): Int {
        val local = millis + TimeZone.getDefault().getOffset(millis)
        return (Math.floorDiv(local, DAY_MS) + EPOCH_JULIAN_DAY).toInt()
    }

    /** Local midnight at the start of Julian day [day]. */
    fun dayStart(day: Int): Long {
        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = (day - EPOCH_JULIAN_DAY) * DAY_MS }
        return Calendar.getInstance().apply {
            clear()
            set(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
        }.timeInMillis
    }

    /** All the calendars on the phone, by account. Blocking. */
    fun calendars(context: Context): List<CalendarInfo> {
        if (!hasPermission(context)) return emptyList()
        val list = mutableListOf<CalendarInfo>()
        try {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(
                    CalendarContract.Calendars._ID,
                    CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                    CalendarContract.Calendars.ACCOUNT_NAME,
                    CalendarContract.Calendars.CALENDAR_COLOR,
                    CalendarContract.Calendars.VISIBLE,
                ),
                null, null, null
            )?.use { c ->
                while (c.moveToNext()) list += CalendarInfo(
                    id = c.getLong(0),
                    name = c.getString(1).orEmpty(),
                    account = c.getString(2).orEmpty(),
                    color = c.getInt(3),
                    visible = c.getInt(4) == 1,
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return list.sortedWith(compareBy({ it.account.lowercase() }, { it.name.lowercase() }))
    }

    /** Occurrences touching days [firstDay]..[lastDay] from the calendars chosen in [config]. Blocking. */
    fun events(context: Context, firstDay: Int, lastDay: Int, config: CalendarWidgetConfig): List<Event> {
        if (!hasPermission(context)) return emptyList()
        val uri = CalendarContract.Instances.CONTENT_BY_DAY_URI.buildUpon().also {
            ContentUris.appendId(it, firstDay.toLong())
            ContentUris.appendId(it, lastDay.toLong())
        }.build()
        val selection = StringBuilder()
        if (config.calendars.isEmpty()) selection.append("${CalendarContract.Instances.VISIBLE} = 1")
        else selection.append("${CalendarContract.Instances.CALENDAR_ID} IN (${config.calendars.joinToString(",")})")
        selection.append(" AND (${CalendarContract.Instances.STATUS} IS NULL OR ${CalendarContract.Instances.STATUS} != ${CalendarContract.Instances.STATUS_CANCELED})")
        val list = mutableListOf<Event>()
        try {
            context.contentResolver.query(
                uri,
                arrayOf(
                    CalendarContract.Instances.EVENT_ID,
                    CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.END,
                    CalendarContract.Instances.ALL_DAY,
                    CalendarContract.Instances.DISPLAY_COLOR,
                    CalendarContract.Instances.START_DAY,
                    CalendarContract.Instances.END_DAY,
                    CalendarContract.Instances.SELF_ATTENDEE_STATUS,
                    CalendarContract.Instances.CALENDAR_ID,
                    CalendarContract.Instances.EVENT_LOCATION,
                ),
                selection.toString(), null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    val allDay = c.getInt(4) == 1
                    if (allDay && !config.showAllDay) continue
                    if (!config.showDeclined && c.getInt(8) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    val begin = c.getLong(2)
                    val end = c.getLong(3).coerceAtLeast(begin)
                    list += Event(
                        id = c.getLong(0),
                        title = c.getString(1).orEmpty(),
                        begin = begin,
                        end = end,
                        allDay = allDay,
                        color = config.calendarColors[c.getLong(9)] ?: c.getInt(5),
                        calendarId = c.getLong(9),
                        startDay = c.getInt(6),
                        // A timed event ending at midnight doesn't show on the next day
                        endDay = if (allDay) c.getInt(7) else julianDay(if (end > begin) end - 1 else end),
                        location = c.getString(10).orEmpty(),
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return list.sortedWith(compareBy({ !it.allDay }, { it.begin }, { it.end }))
    }

    /** An event found by the search: the occurrence shown (the next one, else the last). */
    class Found(val event: Event, val location: String)

    /**
     * Events of the visible calendars whose title or place holds [query], from a year ago to two
     * years ahead: one row per event, its next occurrence (or the last one when all are past),
     * the coming ones first. Blocking.
     */
    fun search(context: Context, query: String, max: Int): List<Found> {
        if (!hasPermission(context) || query.isBlank()) return emptyList()
        val now = System.currentTimeMillis()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, now - 365 * DAY_MS)
            ContentUris.appendId(it, now + 2 * 365 * DAY_MS)
        }.build()
        val like = "%" + query.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        val selection = "${CalendarContract.Instances.VISIBLE} = 1" +
                " AND (${CalendarContract.Instances.STATUS} IS NULL OR ${CalendarContract.Instances.STATUS} != ${CalendarContract.Instances.STATUS_CANCELED})" +
                " AND (${CalendarContract.Instances.TITLE} LIKE ? ESCAPE '\\' OR ${CalendarContract.Instances.EVENT_LOCATION} LIKE ? ESCAPE '\\')"
        val byEvent = HashMap<Long, Found>()
        try {
            context.contentResolver.query(
                uri,
                arrayOf(
                    CalendarContract.Instances.EVENT_ID,
                    CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.END,
                    CalendarContract.Instances.ALL_DAY,
                    CalendarContract.Instances.DISPLAY_COLOR,
                    CalendarContract.Instances.START_DAY,
                    CalendarContract.Instances.END_DAY,
                    CalendarContract.Instances.CALENDAR_ID,
                    CalendarContract.Instances.EVENT_LOCATION,
                ),
                selection, arrayOf(like, like), null
            )?.use { c ->
                while (c.moveToNext()) {
                    val begin = c.getLong(2)
                    val end = c.getLong(3).coerceAtLeast(begin)
                    val allDay = c.getInt(4) == 1
                    val event = Event(
                        id = c.getLong(0),
                        title = c.getString(1).orEmpty(),
                        begin = begin,
                        end = end,
                        allDay = allDay,
                        color = c.getInt(5),
                        calendarId = c.getLong(8),
                        startDay = c.getInt(6),
                        endDay = if (allDay) c.getInt(7) else julianDay(if (end > begin) end - 1 else end),
                    )
                    val old = byEvent[event.id]?.event
                    // The first occurrence not over yet; while all are over, the latest
                    val better = old == null || when {
                        end > now && old.end > now -> begin < old.begin
                        end > now -> true
                        old.end > now -> false
                        else -> begin > old.begin
                    }
                    if (better) byEvent[event.id] = Found(event, c.getString(9).orEmpty())
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        val (coming, past) = byEvent.values.partition { it.event.end > now }
        return (coming.sortedBy { it.event.begin } + past.sortedByDescending { it.event.begin }).take(max)
    }

    private fun start(context: Context, intent: Intent) {
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            context.showToast(context.getString(app.olauncher.R.string.ml_cal_no_app))
        }
    }

    fun openEvent(context: Context, event: Event) = start(
        context,
        Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, event.id))
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.begin)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.end)
    )

    /** The calendar app on [day]. */
    fun openDay(context: Context, day: Int) {
        val uri = CalendarContract.CONTENT_URI.buildUpon().appendPath("time")
        ContentUris.appendId(uri, dayStart(day) + 12 * 3_600_000L)
        start(context, Intent(Intent.ACTION_VIEW, uri.build()))
    }

    /** New event on [day], in the launcher's own editor: at the next hour when it's today, at 9:00 otherwise. */
    fun addEvent(context: Context, day: Int) {
        val startMin = if (day == julianDay(System.currentTimeMillis())) (Calendar.getInstance().get(Calendar.HOUR_OF_DAY) + 1).coerceAtMost(23) * 60 else 9 * 60
        app.olauncher.ui.calendar.EventEditActivity.create(context, day, startMin, startMin + 60)
    }

    fun canWrite(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** The calendars events can be added to (not the read-only ones, e.g. holidays), by account. Blocking. */
    fun writableCalendars(context: Context): List<CalendarInfo> {
        if (!hasPermission(context)) return emptyList()
        val list = mutableListOf<CalendarInfo>()
        try {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(
                    CalendarContract.Calendars._ID,
                    CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                    CalendarContract.Calendars.ACCOUNT_NAME,
                    CalendarContract.Calendars.CALENDAR_COLOR,
                    CalendarContract.Calendars.VISIBLE,
                ),
                "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR}", null, null
            )?.use { c ->
                while (c.moveToNext()) list += CalendarInfo(
                    id = c.getLong(0),
                    name = c.getString(1).orEmpty(),
                    account = c.getString(2).orEmpty(),
                    color = c.getInt(3),
                    visible = c.getInt(4) == 1,
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return list.sortedWith(compareBy({ it.account.lowercase() }, { it.name.lowercase() }))
    }

    /**
     * Of [ids], the calendar with the most events from a month ago to a month ahead: the one in use,
     * where a new event is expected to go (null when none has any). Blocking.
     */
    fun busiestCalendar(context: Context, ids: Set<Long>): Long? {
        if (!hasPermission(context) || ids.isEmpty()) return null
        val now = System.currentTimeMillis()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, now - 30 * DAY_MS)
            ContentUris.appendId(it, now + 30 * DAY_MS)
        }.build()
        val counts = HashMap<Long, Int>()
        try {
            context.contentResolver.query(uri, arrayOf(CalendarContract.Instances.CALENDAR_ID), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    if (id in ids) counts[id] = (counts[id] ?: 0) + 1
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return counts.maxByOrNull { it.value }?.key
    }

    /**
     * Adds an event to [calendarId]. Timed: [begin] / [end] in millis. All day: [begin] / [end] are
     * the UTC midnights of the first day and of the day after the last. [rrule] empty: no repetition;
     * [reminder] minutes before, below 0: none. Returns the event's id, null when it failed. Blocking.
     */
    fun insertEvent(
        context: Context, calendarId: Long, title: String, location: String, notes: String,
        begin: Long, end: Long, allDay: Boolean, rrule: String, reminder: Int,
    ): Long? {
        if (!canWrite(context)) {
            lastInsertError = "WRITE_CALENDAR not granted"
            return null
        }
        lastInsertError = "the calendar gave no id back"
        return try {
            val values = android.content.ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calendarId)
                put(CalendarContract.Events.TITLE, title)
                if (location.isNotBlank()) put(CalendarContract.Events.EVENT_LOCATION, location)
                if (notes.isNotBlank()) put(CalendarContract.Events.DESCRIPTION, notes)
                put(CalendarContract.Events.DTSTART, begin)
                put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
                put(CalendarContract.Events.EVENT_TIMEZONE, if (allDay) "UTC" else TimeZone.getDefault().id)
                if (rrule.isEmpty()) put(CalendarContract.Events.DTEND, end)
                else {
                    // A repeating event has a duration instead of an end
                    put(CalendarContract.Events.RRULE, rrule)
                    put(CalendarContract.Events.DURATION, if (allDay) "P${((end - begin) / DAY_MS).coerceAtLeast(1)}D" else "P${((end - begin) / 1000).coerceAtLeast(0)}S")
                }
                put(CalendarContract.Events.HAS_ALARM, if (reminder >= 0) 1 else 0)
            }
            val id = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)?.let { ContentUris.parseId(it) } ?: return null
            if (reminder >= 0) context.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, android.content.ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, id)
                put(CalendarContract.Reminders.MINUTES, reminder)
                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            })
            lastInsertError = ""
            id
        } catch (e: Exception) {
            e.printStackTrace()
            lastInsertError = "${e.javaClass.simpleName}: ${e.message.orEmpty()}".take(200)
            null
        }
    }

    /** Why the last [insertEvent] failed ("" when it didn't), to tell the user. */
    var lastInsertError = ""
        private set

    /** UTC midnight of Julian day [day] (the times of an all-day event). */
    fun utcDay(day: Int) = (day - EPOCH_JULIAN_DAY) * DAY_MS
}
