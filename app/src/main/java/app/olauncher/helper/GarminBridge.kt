package app.olauncher.helper

import android.content.Context
import android.os.Handler
import android.os.Looper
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
    private const val DAYS = 3
    private const val MAX_PER_DAY = 12
    private const val MAX_TITLE = 48
    /** How long after its last request a watch is still sent the changes by itself. */
    private const val LISTENING_MS = 10 * 60_000L

    private lateinit var context: Context
    private var sdk: ConnectIQ? = null
    private var ready = false
    private val app = IQApp(APP_ID)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    /** The watches that asked, with when (by device id). */
    private val asked = HashMap<Long, Pair<IQDevice, Long>>()

    fun start(appContext: Context) {
        context = appContext.applicationContext
        try {
            val ciq = ConnectIQ.getInstance(context, ConnectIQ.IQConnectType.WIRELESS)
            sdk = ciq
            ciq.initialize(context, false, object : ConnectIQ.ConnectIQListener {
                override fun onSdkReady() {
                    ready = true
                    register()
                }

                override fun onInitializeError(status: ConnectIQ.IQSdkErrorStatus?) {
                    ready = false
                }

                override fun onSdkShutDown() {
                    ready = false
                }
            })
            // A todo changed on the phone: the watches looking at the list see it
            TodoStore.addListener { main.post { pushToListening() } }
        } catch (e: Throwable) {
            e.printStackTrace()
        }
    }

    private val appListener = ConnectIQ.IQApplicationEventListener { device, _, messages, _ ->
        try {
            messages?.forEach { message -> (message as? Map<*, *>)?.let { handle(device, it) } }
        } catch (e: Throwable) {
            e.printStackTrace()
        }
    }

    private fun register() {
        val ciq = sdk ?: return
        try {
            ciq.knownDevices?.forEach { device ->
                try {
                    ciq.registerForAppEvents(device, app, appListener)
                } catch (e: Throwable) {
                    e.printStackTrace()
                }
            }
        } catch (e: Throwable) {
            e.printStackTrace()
        }
    }

    private fun handle(device: IQDevice?, message: Map<*, *>) {
        device ?: return
        when (message["t"]) {
            "get" -> {
                asked[device.deviceIdentifier] = device to System.currentTimeMillis()
                send(device)
            }

            "done" -> {
                asked[device.deviceIdentifier] = device to System.currentTimeMillis()
                val id = message["id"]?.toString()?.toLongOrNull()
                // Its listener sends the new list; an unknown id (already done here) just gets the list again
                if (id == null || TodoStore.complete(context, id) == null) send(device)
            }
        }
    }

    private fun pushToListening() {
        val now = System.currentTimeMillis()
        asked.values.filter { now - it.second < LISTENING_MS }.forEach { send(it.first) }
    }

    private fun send(device: IQDevice) {
        if (!ready) return
        worker.execute {
            val payload = try {
                payload()
            } catch (e: Throwable) {
                e.printStackTrace()
                return@execute
            }
            main.post {
                try {
                    sdk?.sendMessage(device, app, payload) { _, _, _ -> }
                } catch (e: Throwable) {
                    e.printStackTrace()
                }
            }
        }
    }

    /**
     * {"i": [[day offset, kind (0 event, 1 todo, 2 todo done), start minute or -1, end minute or -1,
     * title, todo id or "", place], ...]}, in the order to show them.
     */
    private fun payload(): HashMap<String, Any> {
        val now = System.currentTimeMillis()
        val today = CalendarEvents.julianDay(now)
        val widget = HomeWidgetsRepository(context).load().firstOrNull { it.builtin == CalendarWidgetView.KIND }?.appWidgetId
        val config = if (widget != null) CalendarWidgetRepository(context).load(widget) else CalendarWidgetConfig()
        val events = CalendarEvents.events(context, today, today + DAYS - 1, config).filter { !config.hides(it.calendarId) }
        fun visible(category: Long) = config.todoCategories.isEmpty() || category in config.todoCategories
        val todos = if (config.showTodos) TodoStore.todos(context).filter { !it.done && it.due != NO_DAY && visible(it.category) } else emptyList()
        val history = if (config.showTodos) TodoStore.history(context).filter { visible(it.category) } else emptyList()
        val items = ArrayList<Any>()
        for (offset in 0 until DAYS) {
            val day = today + offset
            // group (whole day, late, at a time, without a time), minute, the row
            val rows = ArrayList<Triple<Int, Int, List<Any>>>()
            events.filter { day in it.startDay..it.endDay }.forEach { e ->
                val start = if (e.allDay || e.startDay < day) -1 else ((e.begin - CalendarEvents.dayStart(day)) / 60_000L).toInt()
                val end = if (start < 0) -1 else if (e.endDay > day) 1440 else ((e.end - CalendarEvents.dayStart(day)) / 60_000L).toInt()
                rows += Triple(if (start < 0) 0 else 2, start, row(offset, 0, start, end, e.title, "", ""))
            }
            todos.filter { (it.due == day && day >= today) || (day == today && it.due < today) }.forEach { t ->
                val time = if (t.time == NO_TIME) -1 else t.time
                val group = if (t.due < today) 1 else if (time < 0) 3 else 2
                rows += Triple(group, time, row(offset, 1, time, -1, t.title, t.id.toString(), ""))
            }
            history.filter { it.day == day }.forEach { d ->
                val time = if (d.time == NO_TIME) -1 else d.time
                rows += Triple(if (time < 0) 3 else 2, time, row(offset, 2, time, -1, d.title, "", ""))
            }
            rows.sortedWith(compareBy({ it.first }, { it.second })).take(MAX_PER_DAY).forEach { items.add(it.third) }
        }
        return hashMapOf("i" to items)
    }

    private fun row(offset: Int, kind: Int, start: Int, end: Int, title: String, id: String, place: String): List<Any> =
        arrayListOf(offset, kind, start, end, title.trim().take(MAX_TITLE), id, place.trim().take(MAX_TITLE))
}
