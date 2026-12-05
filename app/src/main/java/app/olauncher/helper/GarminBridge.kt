package app.olauncher.helper

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.olauncher.R
import app.olauncher.data.CalendarWidgetConfig
import app.olauncher.data.CalendarWidgetRepository
import app.olauncher.data.HomeWidgetsRepository
import app.olauncher.data.NO_DAY
import app.olauncher.data.NO_TIME
import app.olauncher.data.TodoStore
import app.olauncher.ui.widgets.CalendarWidgetView
import com.garmin.android.connectiq.ConnectIQ
import com.garmin.android.connectiq.IQApp
import com.garmin.android.connectiq.IQDevice
import java.util.concurrent.Executors

/**
 * The launcher's side of the Garmin watch app (garmin/ in the repository, a Connect IQ app): when
 * the watch asks, it gets today's and the next days' events and todos, as the calendar widget of
 * home shows them; a todo ticked on the watch is done here too. Everything goes through the
 * Garmin Connect app: without it (or without a watch) nothing happens.
 */
object GarminBridge {

    /** The watch app's id (garmin/manifest.xml). */
    private const val APP_ID = "7851d3dadc6d4923a3a56174ec88eda1"
    /** Only today: the watch shows the day, not the ones after. */
    private const val DAYS = 1
    private const val MAX_PER_DAY = 12
    private const val MAX_TITLE = 48
    private const val REFRESH_MS = 15 * 60_000L
    /** A todo done stays on the watch this long (to take the tick back), then it's gone from its list. */
    private const val DONE_SHOWN_MS = 3 * 60_000L
    private const val PAST_SHOWN_MIN = 5

    private lateinit var context: Context
    private var sdk: ConnectIQ? = null
    private var ready = false
    private val app = IQApp(APP_ID)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    /** The watches that asked, with when (by device id). */
    private val asked = HashMap<Long, Pair<IQDevice, Long>>()

    // What happened so far, for the status shown from the calendar's menu
    private var state = "not started"
    private var registered = "-"
    private var lastReceived = "-"
    private var lastSent = "-"
    private var lastError = "-"

    private fun clock() = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())

    private fun failed(where: String, e: Throwable) {
        e.printStackTrace()
        lastError = "${clock()} $where: ${e.javaClass.simpleName} ${e.message.orEmpty()}".take(160)
    }

    fun start(appContext: Context) {
        context = appContext.applicationContext
        connect()
        // A todo changed on the phone: the watch knows (its glance too, through its background service)
        TodoStore.addListener {
            main.post {
                pushToConnected()
                // And again when a todo just done leaves the watch's list
                main.removeCallbacks(afterDone)
                main.postDelayed(afterDone, DONE_SHOWN_MS + 3_000L)
            }
        }
        main.postDelayed(refresh, REFRESH_MS)
    }

    private val afterDone = Runnable { pushToConnected() }

    /** Now and then the watch gets the list by itself, so its glance isn't left behind (e.g. a new event). */
    private val refresh = object : Runnable {
        override fun run() {
            pushToConnected()
            main.postDelayed(this, REFRESH_MS)
        }
    }

    private fun connect() {
        try {
            state = "starting"
            val ciq = ConnectIQ.getInstance(context, ConnectIQ.IQConnectType.WIRELESS)
            sdk = ciq
            ciq.initialize(context, false, object : ConnectIQ.ConnectIQListener {
                override fun onSdkReady() {
                    ready = true
                    state = "ready"
                    register()
                }

                override fun onInitializeError(status: ConnectIQ.IQSdkErrorStatus?) {
                    ready = false
                    state = "error: $status"
                }

                override fun onSdkShutDown() {
                    ready = false
                    state = "shut down"
                }
            })
        } catch (e: Throwable) {
            state = "error"
            failed("start", e)
        }
    }

    /** Tries again from the start (from the status dialog). */
    fun retry() {
        if (ready) register() else connect()
    }

    /** The link with the watch, line by line (label, value), for whoever is setting it up. */
    fun status(): List<Pair<String, String>> {
        val devices = try {
            sdk?.takeIf { ready }?.knownDevices?.joinToString { d ->
                val s = try {
                    sdk?.getDeviceStatus(d)?.toString() ?: "?"
                } catch (e: Throwable) {
                    "?"
                }
                "${d.friendlyName} ($s)"
            }?.ifEmpty { "none" } ?: "-"
        } catch (e: Throwable) {
            "error: ${e.javaClass.simpleName}"
        }
        return listOf(
            "Garmin Connect" to state,
            "Watches" to devices,
            "Listening to" to registered,
            "Last from watch" to lastReceived,
            "Last to watch" to lastSent,
            "Last error" to lastError,
        )
    }

    private val appListener = ConnectIQ.IQApplicationEventListener { device, _, messages, _ ->
        try {
            lastReceived = "${clock()} ${messages?.joinToString { it?.toString().orEmpty() }.orEmpty()}".take(120)
            messages?.forEach { message -> (message as? Map<*, *>)?.let { handle(device, it) } }
        } catch (e: Throwable) {
            failed("message", e)
        }
    }

    private fun register() {
        val ciq = sdk ?: return
        try {
            val names = ArrayList<String>()
            ciq.knownDevices?.forEach { device ->
                try {
                    ciq.registerForAppEvents(device, app, appListener)
                    names += device.friendlyName.orEmpty()
                    // The watches that asked before the launcher was last started get the list again
                    if (device.deviceIdentifier.toString() in prefs.getStringSet("watches", emptySet()).orEmpty() &&
                        device.deviceIdentifier !in asked
                    ) asked[device.deviceIdentifier] = device to 0L
                    // A watch that connects later is listened to as well
                    ciq.registerForDeviceEvents(device) { d, status ->
                        if (status == IQDevice.IQDeviceStatus.CONNECTED) try {
                            ciq.registerForAppEvents(d, app, appListener)
                            if (d.deviceIdentifier in asked) send(d)
                        } catch (e: Throwable) {
                            failed("listen again", e)
                        }
                    }
                } catch (e: Throwable) {
                    failed("listen", e)
                }
            }
            registered = "${clock()} ${names.joinToString().ifEmpty { "none" }}"
            pushToConnected()
        } catch (e: Throwable) {
            failed("devices", e)
        }
    }

    private val prefs by lazy { context.getSharedPreferences("garmin", Context.MODE_PRIVATE) }

    // What the watch shows, chosen from the calendar's menu (apart from the widget's own settings)

    /** Calendars whose events don't go to the watch. */
    var hiddenCalendars: Set<Long>
        get() = prefs.getStringSet("hidden_calendars", emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()
        set(value) {
            prefs.edit().putStringSet("hidden_calendars", value.map { it.toString() }.toSet()).apply()
            pushToConnected()
        }

    /** Events over for more than [PAST_SHOWN_MIN] minutes leave the watch's list. */
    var hidePast: Boolean
        get() = prefs.getBoolean("hide_past", true)
        set(value) {
            prefs.edit().putBoolean("hide_past", value).apply()
            pushToConnected()
        }

    /** A todo just done stays a few minutes, struck through (else it leaves at once). */
    var showDone: Boolean
        get() = prefs.getBoolean("show_done", true)
        set(value) {
            prefs.edit().putBoolean("show_done", value).apply()
            pushToConnected()
        }

    /** A watch that asked has the app: it is kept (also after the launcher restarts) to send it the list. */
    private fun remember(device: IQDevice) {
        asked[device.deviceIdentifier] = device to System.currentTimeMillis()
        val ids = prefs.getStringSet("watches", emptySet()).orEmpty()
        val id = device.deviceIdentifier.toString()
        if (id !in ids) prefs.edit().putStringSet("watches", ids + id).apply()
    }

    private fun handle(device: IQDevice?, message: Map<*, *>) {
        device ?: return
        when (message["t"]) {
            "get" -> {
                remember(device)
                send(device)
            }

            "done" -> {
                remember(device)
                val id = message["id"]?.toString()?.toLongOrNull()
                // Its listener sends the new list; an unknown id (already done here) just gets the list again
                if (id == null || TodoStore.complete(context, id) == null) send(device)
            }

            // A tick taken back on the watch: the latest completion of that todo is undone
            "undo" -> {
                remember(device)
                val id = message["id"]?.toString()?.toLongOrNull()
                val record = TodoStore.history(context).filter { it.todoId == id }.maxByOrNull { it.at }
                if (record != null) TodoStore.undo(context, record) else send(device)
            }
        }
    }

    /** Only the watches that asked at least once: the others don't have the app. */
    private fun pushToConnected() {
        if (!ready || asked.isEmpty()) return
        asked.values.forEach { (device, _) ->
            val connected = try {
                sdk?.getDeviceStatus(device) == IQDevice.IQDeviceStatus.CONNECTED
            } catch (e: Throwable) {
                false
            }
            if (connected) send(device)
        }
    }

    private fun send(device: IQDevice) {
        if (!ready) return
        worker.execute {
            val payload = try {
                payload()
            } catch (e: Throwable) {
                failed("list", e)
                return@execute
            }
            main.post {
                try {
                    val rows = (payload["i"] as? List<*>)?.size ?: 0
                    lastSent = "${clock()} $rows rows, sending"
                    sdk?.sendMessage(device, app, payload) { _, _, status -> lastSent = "${clock()} $rows rows: $status" }
                } catch (e: Throwable) {
                    failed("send", e)
                }
            }
        }
    }

    /**
     * {"i": [[day offset, kind (0 event, 1 todo, 2 todo done), start minute or -1, end minute or -1,
     * title, todo id or "", place, days late (a todo of the days before, as on the widget; else 0)], ...],
     * "w": the week's number, "n": the words for "nothing left to do" (for the watch face),
     * "p": minutes after which an event that is over leaves the list (-1: it stays)}, the rows in the order to show them.
     */
    private fun payload(): HashMap<String, Any> {
        val now = System.currentTimeMillis()
        val today = CalendarEvents.julianDay(now)
        val widget = HomeWidgetsRepository(context).load().firstOrNull { it.builtin == CalendarWidgetView.KIND }?.appWidgetId
        val config = if (widget != null) CalendarWidgetRepository(context).load(widget) else CalendarWidgetConfig()
        val events = CalendarEvents.events(context, today, today + DAYS - 1, config).let { all ->
            val hidden = hiddenCalendars
            val past = hidePast
            all.filter { !config.hides(it.calendarId) && it.calendarId !in hidden && !(past && !it.allDay && it.end + PAST_SHOWN_MIN * 60_000L <= now) }
        }
        fun visible(category: Long) = config.todoCategories.isEmpty() || category in config.todoCategories
        val todos = if (config.showTodos) TodoStore.todos(context).filter { !it.done && it.due != NO_DAY && visible(it.category) } else emptyList()
        val history = if (config.showTodos && showDone) TodoStore.history(context).filter { visible(it.category) } else emptyList()
        val items = ArrayList<Any>()
        for (offset in 0 until DAYS) {
            val day = today + offset
            // group (whole day, late, at a time, without a time), minute, the row
            val rows = ArrayList<Triple<Int, Int, List<Any>>>()
            events.filter { day in it.startDay..it.endDay }.forEach { e ->
                val start = if (e.allDay || e.startDay < day) -1 else ((e.begin - CalendarEvents.dayStart(day)) / 60_000L).toInt()
                val end = if (start < 0) -1 else if (e.endDay > day) 1440 else ((e.end - CalendarEvents.dayStart(day)) / 60_000L).toInt()
                rows += Triple(if (start < 0) 0 else 2, start, row(offset, 0, start, end, e.title, "", e.location, 0))
            }
            todos.filter { (it.due == day && day >= today) || (day == today && it.due < today) }.forEach { t ->
                val time = if (t.time == NO_TIME) -1 else t.time
                val group = if (t.due < today) 1 else if (time < 0) 3 else 2
                rows += Triple(group, time, row(offset, 1, time, -1, t.title, t.id.toString(), "", if (t.due < today) today - t.due else 0))
            }
            history.filter { it.day == day && now - it.at < DONE_SHOWN_MS }.forEach { d ->
                val time = if (d.time == NO_TIME) -1 else d.time
                rows += Triple(if (time < 0) 3 else 2, time, row(offset, 2, time, -1, d.title, d.todoId.toString(), "", 0))
            }
            rows.sortedWith(compareBy({ it.first }, { it.second })).take(MAX_PER_DAY).forEach { items.add(it.third) }
        }
        val week = java.util.Calendar.getInstance().apply {
            firstDayOfWeek = java.util.Calendar.MONDAY
            minimalDaysInFirstWeek = 4
        }.get(java.util.Calendar.WEEK_OF_YEAR)
        return hashMapOf("i" to items, "w" to week, "n" to context.getString(R.string.ml_garmin_nothing_left),
            "p" to if (hidePast) PAST_SHOWN_MIN else -1)
    }

    private fun row(offset: Int, kind: Int, start: Int, end: Int, title: String, id: String, place: String, late: Int): List<Any> =
        arrayListOf(offset, kind, start, end, plain(title).take(MAX_TITLE), id, plain(place).take(MAX_TITLE), late)

    /** Without emoji and other pictures: the watch has no glyphs for them (they stay on the phone). */
    private fun plain(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            val picture = cp >= 0x1F000 || cp in 0x2190..0x2BFF || cp in 0xFE00..0xFE0F || cp in 0x3000..0x303F ||
                    cp == 0x200D || cp == 0x20E3 || cp == 0x3297 || cp == 0x3299 || cp == 0x00A9 || cp == 0x00AE || cp == 0x2122
            if (!picture) out.appendCodePoint(cp)
        }
        return out.toString().replace(Regex("\\s+"), " ").trim()
    }
}
