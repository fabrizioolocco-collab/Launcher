package app.olauncher.ui.youtube

import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * A video in a list: what the search and a channel's page give. An episode of a podcast is one too
 * (see [PodcastApi]): its id starts with "p:", [audio] is the address of its sound, [image] its cover.
 */
data class YtVideo(
    val id: String, val title: String, val channel: String, val channelId: String, val info: String, val duration: String,
    val audio: String = "", val image: String = ""
) {
    val isEpisode get() = id.startsWith("p:")
    val thumbnail get() = if (isEpisode) image else "https://i.ytimg.com/vi/$id/mqdefault.jpg"
}

/** A channel: in the search results and in the grid of the subscriptions. */
data class YtChannel(val id: String, val name: String, val avatar: String, val info: String = "")

/** What the player needs to play a video. Either [videoUrl] + [audioUrl], or [muxedUrl], or [hlsUrl]. */
class YtStreams(
    val title: String,
    val author: String,
    val channelId: String,
    val userAgent: String,
    /** Which client gave them, and its place in the list: the next one is asked when these don't play. */
    val client: String,
    val clientIndex: Int,
    /** Video-only streams, one per height, best first. */
    val videos: List<Pair<Int, String>>,
    /** The ones of [videos] that are H.264, which is what can be put in an MP4 file with the sound. */
    val mp4Videos: List<Pair<Int, String>>,
    val audioUrl: String?,
    val muxedUrl: String?,
    val hlsUrl: String?,
    val live: Boolean,
    /** What the page of the video shows under it: its words, how many saw it, how long it is, when it came out (yyyy-mm-dd). */
    val description: String = "",
    val views: Long = -1,
    val seconds: Long = 0,
    val published: String = ""
)

/** A page of a search: its videos and channels, and the ticket for the page after it (null at the end). */
class YtPage(val items: List<Any>, val next: String?)

/** The first page of a channel: the channel as YouTube names it now, its latest videos, the ticket for the older ones. */
data class YtChannelPage(val info: YtChannel?, val videos: List<YtVideo>, val next: String?)

class YtException(message: String) : IOException(message)

/**
 * The little of YouTube this app needs, asked to the same endpoints its own apps use, with no
 * account: the search, the videos of a channel and the streams of a video.
 */
object YouTubeApi {

    private const val HOST = "https://www.youtube.com/youtubei/v1/"
    private const val WEB_VERSION = "2.20250312.04.00"
    private const val WEB_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    /** The clients asked for the streams, in order: their addresses play as they are. */
    private class Client(val id: String, val agent: String, val fields: JSONObject) {
        val version: String get() = fields.getString("clientVersion")
        val key: String get() = fields.optString("clientName") + " " + version
    }

    /** The clients written here, for when the list kept up to date can't be had. */
    private val builtIn = listOf(
        // Apple Vision: its addresses play with no token and no script (not the videos made for kids)
        Client(
            "101", "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
            JSONObject().put("clientName", "VISIONOS").put("clientVersion", "1.02").put("deviceMake", "Apple")
                .put("deviceModel", "RealityDevice17,1").put("osName", "visionOS").put("osVersion", "26.5.23O471")
        ),
        // YouTube Create for iPhone: H.264 and AAC only, no token either; it also plays the videos made for kids
        Client(
            "92", "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            JSONObject().put("clientName", "IOS_PRODUCER").put("clientVersion", "0.147.945").put("deviceMake", "Apple")
                .put("deviceModel", "iPhone16,2").put("osName", "iPhone").put("osVersion", "18.3.2.22D82")
        ),
        // These now mostly want a token to fetch their streams (HTTP 403): kept last, for when they don't
        Client(
            "28", "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            JSONObject().put("clientName", "ANDROID_VR").put("clientVersion", "1.65.10").put("deviceMake", "Oculus")
                .put("deviceModel", "Quest 3").put("androidSdkVersion", 32).put("osName", "Android").put("osVersion", "12L")
        ),
        Client(
            "5", "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            JSONObject().put("clientName", "IOS").put("clientVersion", "21.26.4").put("deviceMake", "Apple")
                .put("deviceModel", "iPhone16,2").put("osName", "iPhone").put("osVersion", "18.3.2.22D82")
        ),
        Client(
            "3", "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip",
            JSONObject().put("clientName", "ANDROID").put("clientVersion", "21.26.364").put("androidSdkVersion", 30)
                .put("osName", "Android").put("osVersion", "11")
        )
    )

    /**
     * The clients asked now: the list that yt-dlp keeps up to date (YouTube changes which clients get
     * streams every few months, and yt-dlp follows within days), then the ones written here.
     */
    @Volatile
    private var players: List<Client> = builtIn

    val clientCount get() = players.size

    /** Where the list read from yt-dlp is kept between one start and the next. */
    @Volatile
    private var clientsFile: File? = null
    private var clientsTime = 0L
    private var clientsAsked = 0L

    private const val CLIENTS_SOURCE = "https://raw.githubusercontent.com/yt-dlp/yt-dlp/master/yt_dlp/extractor/youtube/_base.py"

    /** What a client needs from the phone before asking: the visitor kept and the list of clients kept. */
    fun prepare(ctx: android.content.Context) {
        if (visitor == null) visitor = YtStore.visitor(ctx)
        if (clientsFile != null) return
        val file = File(ctx.filesDir, "yt_clients.txt")
        clientsFile = file
        runCatching {
            if (file.exists()) {
                val list = parseClients(file.readText())
                if (list.isNotEmpty()) {
                    players = merge(list)
                    clientsTime = file.lastModified()
                }
            }
        }
    }

    /**
     * Reads the list again from yt-dlp when it is a day old, or when [force] (no client gave streams)
     * and it was not read in the last ten minutes. True when the list has changed.
     */
    @Synchronized
    private fun refreshClients(force: Boolean): Boolean {
        val now = System.currentTimeMillis()
        if (!force && now - clientsTime < 24 * 3600_000L) return false
        if (now - clientsAsked < 10 * 60_000L) return false
        clientsAsked = now
        return runCatching {
            val conn = URL(CLIENTS_SOURCE).openConnection() as HttpURLConnection
            val text = try {
                conn.connectTimeout = 6000
                conn.readTimeout = 8000
                if (conn.responseCode !in 200..299) return false
                conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
            val list = parseClients(text)
            if (list.isEmpty()) return false
            clientsTime = now
            clientsFile?.let { f -> runCatching { f.writeText(text) } }
            val merged = merge(list)
            val changed = merged.map { it.key } != players.map { it.key }
            players = merged
            changed
        }.getOrDefault(false)
    }

    /** The clients read first, then those written here that they don't already name. */
    private fun merge(read: List<Client>): List<Client> {
        val keys = read.map { it.key }.toSet()
        return read + builtIn.filter { it.key !in keys }
    }

    /**
     * The clients of yt-dlp that this app can use: their stream addresses come ready (no YouTube script
     * to run) and need no account. Those that need no token to fetch their streams come first.
     */
    private fun parseClients(source: String): List<Client> {
        val start = source.indexOf("INNERTUBE_CLIENTS = {")
        if (start < 0) return emptyList()
        val end = source.indexOf("\n}\n", start).let { if (it < 0) source.length else it }
        val body = source.substring(start, end)
        val heads = Regex("""(?m)^    '([a-z0-9_]+)': \{""").findAll(body).toList()
        val free = ArrayList<Client>()
        val token = ArrayList<Client>()
        for ((i, head) in heads.withIndex()) {
            val block = body.substring(head.range.first, if (i + 1 < heads.size) heads[i + 1].range.first else body.length)
                .lines().filterNot { it.trimStart().startsWith("#") }.joinToString("\n")
            if (!block.contains("'REQUIRE_JS_PLAYER': False")) continue
            if (block.contains("'REQUIRE_AUTH': True") || block.contains("INNERTUBE_HOST")) continue
            fun str(key: String) = Regex("""'$key': '([^']*)'""").find(block)?.groupValues?.get(1)
            val name = str("clientName") ?: continue
            val version = str("clientVersion") ?: continue
            val agent = str("userAgent") ?: continue
            val id = Regex("""'INNERTUBE_CONTEXT_CLIENT_NAME': (\d+)""").find(block)?.groupValues?.get(1) ?: continue
            val fields = JSONObject().put("clientName", name).put("clientVersion", version)
            for (key in listOf("deviceMake", "deviceModel", "osName", "osVersion")) str(key)?.let { fields.put(key, it) }
            Regex("""'androidSdkVersion': (\d+)""").find(block)?.groupValues?.get(1)?.toIntOrNull()?.let { fields.put("androidSdkVersion", it) }
            val needsToken = block.contains("WEB_PO_TOKEN_POLICIES") ||
                Regex("""StreamingProtocol\.HTTPS: GvsPoTokenPolicy\(\s*required=True""").containsMatchIn(block)
            (if (needsToken) token else free) += Client(id, agent, fields)
        }
        // Those that want a token sometimes play all the same: after the others, a few of them
        return free + token.take(3)
    }

    /** The visitor YouTube takes us for: streams asked without one are often refused when they are fetched. */
    @Volatile
    var visitor: String? = null

    private fun visitor(): String? {
        visitor?.let { return it }
        runCatching { web("visitor_id", JSONObject()) }
        return visitor
    }

    private fun locale(fields: JSONObject): JSONObject {
        val l = Locale.getDefault()
        return fields.put("hl", l.language.ifBlank { "en" }).put("gl", l.country.ifBlank { "US" })
    }

    private fun post(endpoint: String, client: JSONObject, clientId: String, agent: String, body: JSONObject): JSONObject {
        val known = visitor
        if (known != null) client.put("visitorData", known)
        body.put("context", JSONObject().put("client", locale(client)))
        val conn = URL("$HOST$endpoint?prettyPrint=false").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", agent)
            conn.setRequestProperty("X-YouTube-Client-Name", clientId)
            conn.setRequestProperty("X-YouTube-Client-Version", client.getString("clientVersion"))
            conn.setRequestProperty("Origin", "https://www.youtube.com")
            conn.setRequestProperty("Cookie", "SOCS=CAI")
            if (known != null) conn.setRequestProperty("X-Goog-Visitor-Id", known)
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            if (code !in 200..299) throw YtException("HTTP $code")
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            if (visitor == null) json.optJSONObject("responseContext")?.optString("visitorData")?.takeIf { it.isNotBlank() }?.let { visitor = it }
            return json
        } finally {
            conn.disconnect()
        }
    }

    private fun web(endpoint: String, body: JSONObject) =
        post(endpoint, JSONObject().put("clientName", "WEB").put("clientVersion", WEB_VERSION), "1", WEB_AGENT, body)

    /** Videos and channels for [query], in the order YouTube gives them. */
    fun search(query: String): YtPage {
        val out = ArrayList<Any>()
        val json = web("search", JSONObject().put("query", query))
        collect(json, out, "", "")
        return YtPage(out, nextToken(json)?.let { "search|$it" })
    }

    /** The videos of one channel that match [query]: the search box of the channel's own page. */
    fun channelSearch(channelId: String, channelName: String, query: String): YtPage {
        val json = web("browse", JSONObject().put("browseId", channelId).put("params", "EgZzZWFyY2jyBgQKAloA").put("query", query))
        val out = ArrayList<Any>()
        collect(json.optJSONObject("contents") ?: JSONObject(), out, channelName, channelId)
        return YtPage(out.filterIsInstance<YtVideo>(), nextToken(json.optJSONObject("contents"))?.let { "browse|$it" })
    }

    /**
     * What comes after a page ([next] is the [YtPage.next] of the page before): older videos of a
     * channel (named here, since its own page doesn't repeat it on every video), more results of a search.
     */
    fun more(next: String, channelName: String, channelId: String): YtPage {
        val endpoint = next.substringBefore('|')
        val json = web(endpoint, JSONObject().put("continuation", next.substringAfter('|')))
        val out = ArrayList<Any>()
        collect(json, out, channelName, channelId)
        return YtPage(out, nextToken(json)?.let { "$endpoint|$it" })
    }

    /** The ticket for the next page: it sits where the list ends. */
    private fun nextToken(node: Any?): String? =
        find(node, "continuationItemRenderer")?.let { find(it, "continuationCommand") }?.optString("token")?.takeIf { it.isNotBlank() }

    /** The channel as YouTube names it now, and its latest videos. */
    fun channel(id: String): YtChannelPage {
        var info: YtChannel? = null
        var next: String? = null
        val out = ArrayList<Any>()
        try {
            val json = web("browse", JSONObject().put("browseId", id).put("params", "EgZ2aWRlb3PyBgQKAjoA"))
            val meta = json.optJSONObject("metadata")?.optJSONObject("channelMetadataRenderer")
            val name = meta?.optString("title").orEmpty()
            if (meta != null && name.isNotBlank()) info = YtChannel(id, name, thumb(meta.optJSONObject("avatar")))
            collect(json.optJSONObject("contents") ?: JSONObject(), out, name, id)
            next = nextToken(json.optJSONObject("contents"))?.let { "browse|$it" }
        } catch (e: Exception) {
            if (e is InterruptedException) throw e
        }
        val videos = out.filterIsInstance<YtVideo>()
        return if (videos.isNotEmpty()) YtChannelPage(info, videos, next) else YtChannelPage(info, feed(id), null)
    }

    /** The public feed of a channel: its last fifteen videos, for when the page can't be read. */
    private fun feed(id: String): List<YtVideo> {
        val conn = URL("https://www.youtube.com/feeds/videos.xml?channel_id=$id").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.setRequestProperty("User-Agent", WEB_AGENT)
            if (conn.responseCode !in 200..299) throw YtException("HTTP ${conn.responseCode}")
            val out = ArrayList<YtVideo>()
            conn.inputStream.use { stream ->
                val xml = Xml.newPullParser()
                xml.setInput(stream, null)
                var author = ""
                var videoId = ""
                var title = ""
                var published = ""
                var inEntry = false
                var event = xml.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG) {
                        when (xml.name) {
                            "entry" -> { inEntry = true; videoId = ""; title = ""; published = "" }
                            "yt:videoId", "videoId" -> videoId = xml.nextText()
                            "title" -> if (inEntry) title = xml.nextText()
                            "published" -> if (inEntry) published = xml.nextText().take(10)
                            "name" -> if (author.isEmpty()) author = xml.nextText()
                        }
                    } else if (event == XmlPullParser.END_TAG && xml.name == "entry") {
                        inEntry = false
                        if (videoId.isNotBlank()) out.add(YtVideo(videoId, title, author, id, published, ""))
                    }
                    event = xml.next()
                }
            }
            return out
        } finally {
            conn.disconnect()
        }
    }

    /** The streams of a video, from the first client (from the [from]th on) that gives playable ones. */
    fun streams(videoId: String, from: Int = 0): YtStreams {
        // A new list is taken only at the start: while the clients are run in turn, their places stay the same
        if (from == 0) refreshClients(false)
        try {
            return streamsFrom(videoId, if (from < players.size) from else 0)
        } catch (e: YtException) {
            // None gave streams: the list may be old, YouTube may have just changed; with a new one, all again
            if (refreshClients(true)) return streamsFrom(videoId, 0)
            throw e
        }
    }

    private fun streamsFrom(videoId: String, from: Int): YtStreams {
        val players = players
        val refusals = ArrayList<String>()
        visitor()
        for (index in from until players.size) {
            val client = players[index]
            try {
                val json = post(
                    "player", JSONObject(client.fields.toString()), client.id, client.agent,
                    JSONObject().put("videoId", videoId).put("contentCheckOk", true).put("racyCheckOk", true)
                )
                val name = client.fields.optString("clientName") + " " + client.version
                val status = json.optJSONObject("playabilityStatus")
                if (status?.optString("status") != "OK") {
                    // Why each client was refused: the reason, else the words of its error screen, else the bare status
                    val why = status?.optString("reason")?.takeIf { it.isNotBlank() }
                        ?: status?.optJSONObject("errorScreen")?.let { text(find(it, "subreason")).ifBlank { text(find(it, "reason")) } }?.takeIf { it.isNotBlank() }
                        ?: status?.optString("status")?.takeIf { it.isNotBlank() } ?: "no status"
                    refusals += "$name: $why"
                    continue
                }
                val data = json.optJSONObject("streamingData")
                if (data == null) {
                    refusals += "$name: no streams"
                    continue
                }
                val details = json.optJSONObject("videoDetails")
                val adaptive = data.optJSONArray("adaptiveFormats") ?: JSONArray()

                // One video-only stream per height: H.264 when there is one (every phone decodes it), else what there is
                val byHeight = HashMap<Int, JSONObject>()
                var audio: JSONObject? = null
                for (i in 0 until adaptive.length()) {
                    val f = adaptive.optJSONObject(i) ?: continue
                    val url = f.optString("url")
                    if (url.isBlank()) continue
                    val mime = f.optString("mimeType")
                    if (mime.startsWith("video/")) {
                        val h = f.optInt("height")
                        if (h <= 0 || h > 1080 || mime.contains("av01")) continue
                        val old = byHeight[h]
                        if (old == null || rank(f) > rank(old)) byHeight[h] = f
                    } else if (mime.startsWith("audio/mp4")) {
                        val track = f.optJSONObject("audioTrack")
                        // Dubbed videos carry a track per language: the original one is kept
                        if (track != null && !track.optBoolean("audioIsDefault", true)) continue
                        if (audio == null || f.optInt("bitrate") > audio.optInt("bitrate")) audio = f
                    }
                }
                val muxed = data.optJSONArray("formats")?.let { formats ->
                    (0 until formats.length()).mapNotNull { formats.optJSONObject(it) }
                        .filter { it.optString("url").isNotBlank() }
                        .maxByOrNull { it.optInt("height") }?.optString("url")
                }
                val hls = data.optString("hlsManifestUrl").takeIf { it.isNotBlank() }
                val videos = if (audio != null) byHeight.entries.sortedByDescending { it.key }.map { it.key to it.value.optString("url") } else emptyList()
                val mp4Videos = if (audio != null) byHeight.entries.filter { it.value.optString("mimeType").contains("avc1") }
                    .sortedByDescending { it.key }.map { it.key to it.value.optString("url") } else emptyList()
                if (videos.isEmpty() && muxed == null && hls == null) {
                    // Streams that need YouTube's script to unlock their addresses: none of them plays here
                    refusals += "$name: " + if (adaptive.length() > 0) "locked streams" else "no streams"
                    continue
                }
                return YtStreams(
                    title = details?.optString("title").orEmpty(),
                    author = details?.optString("author").orEmpty(),
                    channelId = details?.optString("channelId").orEmpty(),
                    userAgent = client.agent,
                    mp4Videos = mp4Videos,
                    client = client.fields.optString("clientName"),
                    clientIndex = index,
                    videos = videos,
                    audioUrl = audio?.optString("url"),
                    muxedUrl = muxed,
                    hlsUrl = hls,
                    live = details?.optBoolean("isLive") == true || details?.optBoolean("isLiveContent") == true && videos.isEmpty(),
                    description = details?.optString("shortDescription").orEmpty(),
                    views = details?.optString("viewCount")?.toLongOrNull() ?: -1,
                    seconds = details?.optString("lengthSeconds")?.toLongOrNull() ?: 0,
                    published = json.optJSONObject("microformat")?.optJSONObject("playerMicroformatRenderer")
                        ?.let { it.optString("publishDate").ifBlank { it.optString("uploadDate") } }.orEmpty().take(10)
                )
            } catch (e: Exception) {
                if (e is InterruptedException) throw e
                refusals += client.fields.optString("clientName") + " " + client.version + ": " + (e.message ?: e.javaClass.simpleName)
            }
        }
        throw YtException(refusals.joinToString("\n"))
    }

    private fun rank(format: JSONObject): Int {
        val mime = format.optString("mimeType")
        val codec = if (mime.contains("avc1")) 2 else 1
        // 60 fps over 30 within the same codec
        return codec * 1000 + format.optInt("fps")
    }

    // ---- reading the lists ----

    /** Walks the answer and keeps every video and channel it meets, wherever YouTube has put them this month. */
    private fun collect(node: Any?, out: MutableList<Any>, channelName: String, channelId: String) {
        when (node) {
            is JSONObject -> {
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = node.opt(key)
                    when {
                        key == "videoRenderer" && value is JSONObject -> video(value, channelName, channelId)?.let { out.add(it) }
                        key == "channelRenderer" && value is JSONObject -> channelItem(value)?.let { out.add(it) }
                        key == "lockupViewModel" && value is JSONObject -> lockup(value, channelName, channelId)?.let { out.add(it) }
                        else -> collect(value, out, channelName, channelId)
                    }
                }
            }
            is JSONArray -> for (i in 0 until node.length()) collect(node.opt(i), out, channelName, channelId)
        }
    }

    private fun video(v: JSONObject, channelName: String, channelId: String): YtVideo? {
        val id = v.optString("videoId")
        if (id.isBlank() || membersOnly(v)) return null
        val owner = v.optJSONObject("ownerText") ?: v.optJSONObject("longBylineText") ?: v.optJSONObject("shortBylineText")
        val ownerRun = owner?.optJSONArray("runs")?.optJSONObject(0)
        val ownerId = ownerRun?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty()
        val info = listOf(text(v.optJSONObject("shortViewCountText") ?: v.optJSONObject("viewCountText")), text(v.optJSONObject("publishedTimeText")))
            .filter { it.isNotBlank() }.joinToString(" · ")
        return YtVideo(
            id, text(v.optJSONObject("title")),
            text(owner).ifBlank { channelName }, ownerId.ifBlank { channelId },
            info, text(v.optJSONObject("lengthText"))
        )
    }

    private fun channelItem(c: JSONObject): YtChannel? {
        val id = c.optString("channelId")
        if (id.isBlank()) return null
        // Where the subscribers are depends on whether the channel has a @handle
        val counts = listOf(text(c.optJSONObject("videoCountText")), text(c.optJSONObject("subscriberCountText")))
        return YtChannel(id, text(c.optJSONObject("title")), thumb(c.optJSONObject("thumbnail")), counts.firstOrNull { it.isNotBlank() && !it.startsWith("@") }.orEmpty())
    }

    /** The newer shape of a video in a list. */
    private fun lockup(l: JSONObject, channelName: String, channelId: String): YtVideo? {
        if (l.optString("contentType") != "LOCKUP_CONTENT_TYPE_VIDEO") return null
        val id = l.optString("contentId")
        if (id.isBlank() || membersOnly(l)) return null
        val meta = l.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
        val parts = ArrayList<String>()
        val rows = meta?.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")
        if (rows != null) for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i)?.optJSONArray("metadataParts") ?: continue
            for (j in 0 until row.length()) {
                val t = row.optJSONObject(j)?.optJSONObject("text")?.optString("content").orEmpty()
                if (t.isNotBlank()) parts.add(t)
            }
        }
        // In a search the first part is the channel; on a channel's page every part is about the video
        val owner = if (channelName.isBlank() && parts.size > 1) parts.removeAt(0) else channelName
        return YtVideo(
            id, meta?.optJSONObject("title")?.optString("content").orEmpty(), owner, channelId,
            parts.joinToString(" · "), find(l.optJSONObject("contentImage"), "thumbnailBadgeViewModel")?.optString("text").orEmpty()
        )
    }

    /** A video only the paying members of its channel can watch: it carries a badge that says so. */
    private fun membersOnly(item: JSONObject): Boolean {
        val json = item.toString()
        return json.contains("MEMBERS_ONLY") || json.contains("\"Members only\"") || json.contains("\"Solo per gli abbonati\"")
    }

    private fun find(node: Any?, name: String): JSONObject? {
        when (node) {
            is JSONObject -> {
                node.optJSONObject(name)?.let { return it }
                val keys = node.keys()
                while (keys.hasNext()) find(node.opt(keys.next()), name)?.let { return it }
            }
            is JSONArray -> for (i in 0 until node.length()) find(node.opt(i), name)?.let { return it }
        }
        return null
    }

    private fun text(o: JSONObject?): String {
        if (o == null) return ""
        val simple = o.optString("simpleText")
        if (simple.isNotBlank()) return simple
        val runs = o.optJSONArray("runs") ?: return ""
        return (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }
    }

    /** The largest of a list of thumbnails, as a full address. */
    private fun thumb(o: JSONObject?): String {
        val list = o?.optJSONArray("thumbnails") ?: return ""
        val url = list.optJSONObject(list.length() - 1)?.optString("url").orEmpty()
        return if (url.startsWith("//")) "https:$url" else url
    }
}
