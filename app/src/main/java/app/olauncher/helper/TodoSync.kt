package app.olauncher.helper

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.olauncher.data.Todo
import app.olauncher.data.TodoStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The todos shared with Claude through the user's own server (server/ in the repository). The phone
 * owns them: each time it sends all of them and takes the changes Claude asked for (new, changed,
 * done, deleted), which are applied here in order. Without a server set nothing happens.
 */
object TodoSync {
    /** Not in the backups: it holds a password. */
    private const val PREFS = "app.minimalauncher.todosync"
    private const val KEY_URL = "url"
    private const val KEY_PASSWORD = "password"
    /** Which data of the server [KEY_ACK] counts on: a server started from nothing has another. */
    private const val KEY_EPOCH = "epoch"
    /** The last of Claude's changes applied here. */
    private const val KEY_ACK = "ack"
    private const val KEY_LAST = "last"
    private const val KEY_ERROR = "error"
    private const val WORK = "TODO_SYNC"
    private const val AFTER_CHANGE_MS = 3_000L
    private const val HOME_EVERY_MS = 15_000L

    enum class Problem { NONE, PASSWORD, SERVER, NETWORK }

    private lateinit var context: Context
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var lastTry = 0L

    private val prefs get() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val url: String get() = prefs.getString(KEY_URL, "").orEmpty()
    val enabled get() = url.isNotEmpty() && password.isNotEmpty()
    private val password get() = prefs.getString(KEY_PASSWORD, "").orEmpty()
    /** When the last sync went well (0 = never). */
    val lastSync get() = prefs.getLong(KEY_LAST, 0L)
    val problem get() = Problem.values().getOrElse(prefs.getInt(KEY_ERROR, 0)) { Problem.NONE }

    private val afterChange = Runnable { syncSoon() }

    fun start(appContext: Context) {
        context = appContext.applicationContext
        TodoStore.addListener {
            if (enabled) {
                main.removeCallbacks(afterChange)
                main.postDelayed(afterChange, AFTER_CHANGE_MS)
            }
        }
    }

    /** Home is in front: Claude's changes come in now. */
    fun onHome() {
        if (enabled && System.currentTimeMillis() - lastTry > HOME_EVERY_MS) syncSoon()
    }

    /** "https://" and the path are added or dropped as needed; null when it isn't an address. */
    fun cleanUrl(text: String): String? {
        val t = text.trim()
        val withScheme = if (t.contains("://")) t else "https://$t"
        return try {
            val u = URL(withScheme)
            if (u.protocol != "https" || u.host.isNullOrEmpty() || !u.host.contains('.')) null
            else "https://" + u.host + if (u.port > 0) ":${u.port}" else ""
        } catch (e: Exception) {
            null
        }
    }

    /** Sets the server and tries it; [then] runs on the main thread once tried. */
    fun connect(url: String, password: String, then: () -> Unit) {
        prefs.edit {
            clear()
            putString(KEY_URL, url)
            putString(KEY_PASSWORD, password)
        }
        val request = PeriodicWorkRequestBuilder<TodoSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
        syncSoon(then)
    }

    fun disconnect() {
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
        prefs.edit { clear() }
    }

    fun syncSoon(then: (() -> Unit)? = null) {
        lastTry = System.currentTimeMillis()
        worker.execute {
            sync()
            if (then != null) main.post(then)
        }
    }

    /** One exchange with the server, and a second one to tell what was applied. Blocking. */
    @Synchronized
    fun sync() {
        if (!enabled) return
        val url = url
        val problem = try {
            val ops = exchange(url)
            if (ops.length() > 0) {
                for (i in 0 until ops.length()) {
                    val op = ops.getJSONObject(i)
                    val seq = op.getLong("seq")
                    if (seq <= prefs.getLong(KEY_ACK, 0L)) continue
                    // One that can't be applied must not stop the ones after it
                    try {
                        apply(op)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                    prefs.edit(commit = true) { putLong(KEY_ACK, seq) }
                }
                exchange(url)
            }
            Problem.NONE
        } catch (e: WrongPassword) {
            Problem.PASSWORD
        } catch (e: java.net.UnknownHostException) {
            // No network, or an address that doesn't exist
            Problem.NETWORK
        } catch (e: java.net.SocketException) {
            Problem.NETWORK
        } catch (e: java.net.SocketTimeoutException) {
            Problem.NETWORK
        } catch (e: Exception) {
            e.printStackTrace()
            Problem.SERVER
        }
        // Disconnected or changed meanwhile: this answer is about the server before
        if (url != this.url) return
        prefs.edit {
            putInt(KEY_ERROR, problem.ordinal)
            if (problem == Problem.NONE) putLong(KEY_LAST, System.currentTimeMillis())
        }
    }

    private class WrongPassword : Exception()

    /** Sends the todos, returns Claude's changes after the last one applied. */
    private fun exchange(url: String): JSONArray {
        val body = JSONObject()
            .put("epoch", prefs.getString(KEY_EPOCH, "").orEmpty())
            .put("ack", prefs.getLong(KEY_ACK, 0L))
            .put("tz", TimeZone.getDefault().id)
            .put("categories", JSONArray().also { a -> TodoStore.categories(context).forEach { a.put(it.toJson()) } })
            .put("todos", JSONArray().also { a -> TodoStore.todos(context).filter { !it.done }.forEach { a.put(it.toJson()) } })
            .put("done", JSONArray().also { a -> TodoStore.history(context).forEach { a.put(it.toJson()) } })
        val connection = URL("$url/sync").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.doOutput = true
            // The password stays with this server
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Authorization", "Bearer $password")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = connection.responseCode
            if (code == 401) throw WrongPassword()
            if (code != 200) throw java.io.IOException("HTTP $code")
            val answer = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val epoch = answer.getString("epoch")
            if (epoch != prefs.getString(KEY_EPOCH, "")) prefs.edit(commit = true) {
                putString(KEY_EPOCH, epoch)
                putLong(KEY_ACK, 0L)
            }
            return answer.getJSONArray("ops")
        } finally {
            connection.disconnect()
        }
    }

    private fun apply(op: JSONObject) {
        val id = op.getLong("id")
        val known = TodoStore.get(context, id)
        when (op.getString("op")) {
            "create" -> if (known == null) save(JSONObject().put("id", id).put("cr", op.optLong("at")), op.getJSONObject("f"))
            "update" -> if (known != null && !known.done) save(known.toJson(), op.getJSONObject("f"))
            // A recurring one done here too meanwhile has already moved on
            "complete" -> if (known != null && !(known.recurring && known.due != op.optInt("d", known.due)))
                TodoStore.complete(context, id, op.optLong("at", System.currentTimeMillis()))
            "delete" -> if (known != null) TodoStore.delete(context, id)
        }
    }

    private fun save(todo: JSONObject, fields: JSONObject) {
        fields.keys().forEach { todo.put(it, fields.get(it)) }
        val t = Todo.fromJson(todo)
        if (fields.has("d") || fields.has("h") || fields.has("a")) {
            // As when edited by hand: an alert whose time is already past doesn't ring now
            t.snooze = 0L
            t.notified = t.alertTime().takeIf { it in 1..System.currentTimeMillis() } ?: 0L
        }
        TodoStore.save(context, t)
    }
}

/** Every quarter of an hour, also with home closed. */
class TodoSyncWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        withContext(Dispatchers.IO) { TodoSync.sync() }
        return Result.success()
    }
}
