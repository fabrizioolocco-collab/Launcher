package app.olauncher.ui.youtube

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.graphics.drawable.GradientDrawable
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.format.DateUtils
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.util.Linkify
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Locale
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Toast
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import app.olauncher.R
import app.olauncher.helper.dpToPx
import app.olauncher.ui.UiKit
import app.olauncher.ui.media.VideoControls
import app.olauncher.ui.media.VideoTransport
import app.olauncher.ui.media.VideoZoom
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The player: the video on top with its title under it. Leaving it while it plays shrinks it
 * to a floating window; with the screen off, or sent to the background, the sound goes on.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class YtPlayerActivity : AppCompatActivity() {

    private lateinit var root: LinearLayout
    private lateinit var frame: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var spinner: ProgressBar
    private lateinit var infoScroll: ScrollView
    private lateinit var info: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var metaView: TextView
    private lateinit var channelRow: LinearLayout
    private lateinit var channelView: TextView
    private lateinit var avatarView: ImageView
    private lateinit var initialsView: TextView
    private lateinit var followChip: TextView
    private lateinit var favButton: LinearLayout
    private lateinit var laterButton: LinearLayout
    private lateinit var playbackTitle: TextView
    private lateinit var playbackRow: LinearLayout
    private lateinit var qualityValue: TextView
    private lateinit var descCard: LinearLayout
    private lateinit var descView: TextView
    private lateinit var descMore: TextView
    private var descFor: String? = null
    private var descOpen = false
    private lateinit var statusView: TextView
    private lateinit var qualityChip: View
    private lateinit var pipChip: View
    private lateinit var audioChip: View
    private lateinit var exportView: TextView
    private var exportKind = 0

    private val wherePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val now = YtPlayerService.now ?: return@registerForActivityResult
        val target = result.data?.data ?: return@registerForActivityResult
        TubeExport.save(this, now.asVideo(), exportKind, target)
        showNow()
    }

    /** Asks where to put the file, under the name of the video; the saving starts once a place is chosen. */
    private fun askWhere(kind: Int) {
        val now = YtPlayerService.now ?: return
        TubeExport.askNotifications(this)
        val (name, type) = TubeExport.fileFor(now.asVideo(), kind)
        exportKind = kind
        runCatching {
            wherePicker.launch(
                Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type).putExtra(Intent.EXTRA_TITLE, name)
            )
        }
    }

    /** Keeps the episode on the phone for when there is no network, or frees its place. */
    private fun toggleOffline() {
        val now = YtPlayerService.now ?: return
        val episode = now.asVideo()
        if (PodcastDownloads.isDownloaded(this, episode.id) || PodcastDownloads.isDownloading(this, episode.id)) {
            PodcastDownloads.remove(this, episode)
            showNow()
        } else lifecycleScope.launch {
            withContext(Dispatchers.IO) { PodcastDownloads.start(this@YtPlayerActivity, episode) }
            showNow()
        }
    }
    private lateinit var artView: ImageView

    private var controller: ListenableFuture<MediaController>? = null
    private var player: ExoPlayer? = null
    private var loading: Job? = null

    /** How the video is being tried: 0 separate picture and sound, 1 the two in one file, 2 a playlist of pieces. */
    private var mode = 0
    private var usedMode = 0
    private var clientFrom = 0

    /** The video has played with these streams: an error now is an expired address, not a refused one. */
    private var played = false
    private val tried = ArrayList<String>()

    /** Started from the way that played last time instead of from the first: if it fails, the list is run from the top. */
    private var fromSaved = false

    // The same controls and gestures as the launcher's video viewer
    private lateinit var controls: VideoControls
    private lateinit var zoom: VideoZoom
    private lateinit var seekLabel: TextView
    private lateinit var fullButton: ImageView
    private lateinit var backButton: ImageView
    private var chromeVisible = false
    private val hideChrome = Runnable { if (chromeVisible && transport.isPlaying) setChrome(false) }

    private val transport = object : VideoTransport {
        // "Playing" also while it buffers: the button shows what a press will do
        override val isPlaying get() = player?.let { it.playWhenReady && it.playbackState != Player.STATE_IDLE && it.playbackState != Player.STATE_ENDED } == true
        override val duration get() = player?.duration?.takeIf { it != C.TIME_UNSET && it > 0 }?.toInt() ?: 0
        override val position get() = player?.currentPosition?.toInt() ?: 0
        override fun seekTo(ms: Int) {
            player?.seekTo(ms.toLong())
        }

        override fun start() {
            val exo = player ?: return
            if (exo.playbackState == Player.STATE_ENDED) exo.seekTo(0)
            exo.play()
        }

        override fun pause() {
            player?.pause()
        }

        override fun setSpeed(speed: Float) {
            player?.setPlaybackSpeed(speed)
        }

        override fun setVolume(volume: Float) {
            player?.volume = volume
        }
    }

    /** Leaving for the sound only: no floating window this time. */
    private var leavingForAudio = false

    private var rotation: OrientationEventListener? = null

    /** Left with back: the video stops, also if it was playing. */
    private var closing = false

    private val canPip by lazy {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }
    private val inPip get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePip()
            controls.refresh()
            updateAwake()
        }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = updateAwake()
        override fun onVideoSizeChanged(videoSize: VideoSize) = updatePip()

        override fun onPlaybackStateChanged(playbackState: Int) {
            // Over: the controls come back, as on a video of the gallery
            if (playbackState == Player.STATE_ENDED && !inPip) setChrome(true)
            updateAwake()
            if (playbackState == Player.STATE_READY && !played) {
                played = true
                val streams = YtPlayerService.now?.streams ?: return
                YtStore.setPath(this@YtPlayerActivity, streams.clientIndex * 10 + usedMode)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val position = player?.currentPosition ?: 0
            if (YtPlayerService.now?.isEpisode == true) {
                // One more try from the same point (the network dropped), then it says why
                if (played) {
                    played = false
                    load(position)
                } else showError(reason(error))
                return
            }
            val streams = YtPlayerService.now?.streams
            if (played || streams == null) {
                // The addresses of a video expire after some hours: the same ones are asked again
                played = false
                load(position)
                return
            }
            // Refused before it ever played: the next way of these streams, then the next client
            tried.add(streams.client + "/" + usedMode + " " + reason(error))
            mode = usedMode + 1
            tryNext(streams, position)
        }
    }

    /** The next way to play: a later way of these streams, else the next client, else all again from the first. */
    private fun tryNext(streams: YtStreams, position: Long) {
        if (modes(streams).any { it >= mode }) play(position)
        else if (streams.clientIndex + 1 < YouTubeApi.clientCount) {
            clientFrom = streams.clientIndex + 1
            mode = 0
            load(position)
        } else if (fromSaved) {
            // The way remembered no longer works: all of them again, from the first
            YtStore.setPath(this, 0)
            fromSaved = false
            mode = 0
            clientFrom = 0
            load(position)
        } else showError(tried.joinToString("\n").ifBlank { getString(R.string.ml_yt_no_streams) })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Turning the phone turns the video, also with the rotation of the system locked
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
        rotation = object : OrientationEventListener(this) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees == ORIENTATION_UNKNOWN) return
                // A side chosen with the button holds until the phone is held that way: then turning it counts again
                val upright = degrees <= 30 || degrees >= 330
                val sideways = degrees in 60..120 || degrees in 240..300
                when (requestedOrientation) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE -> if (sideways) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT -> if (upright) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
                }
            }
        }
        buildLayout()
        setContentView(root)
        applyLayout()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                        requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE ->
                        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    // An episode goes on playing: the bar at the bottom of the list brings back here
                    YtPlayerService.now?.isEpisode == true -> leave()
                    else -> {
                        // Back leaves the video: it stops. The floating window is for home, or its button
                        closing = true
                        YtPlayerService.savePosition()
                        leave()
                    }
                }
            }
        })

        ContextCompat.registerReceiver(
            this, pipReceiver,
            IntentFilter().apply {
                addAction(ACTION_PIP_TOGGLE)
                addAction(ACTION_PIP_AUDIO)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        val token = SessionToken(this, ComponentName(this, YtPlayerService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controller = future
        // Connected means the service is up, and its player with it
        future.addListener({
            if (isDestroyed) return@addListener
            val exo = YtPlayerService.player
            if (exo == null) {
                finish()
                return@addListener
            }
            player = exo
            exo.addListener(listener)
            playerView.player = exo
            updateAwake()
            showVideo(true)
            handleIntent(intent)
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (player != null) handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        val exo = player ?: return
        val id = intent.getStringExtra(EXTRA_ID)
        val now = YtPlayerService.now
        // A link that names a moment of the video: from there, whatever was remembered
        val start = intent.getLongExtra(EXTRA_START, -1L)
        intent.removeExtra(EXTRA_START)
        if (id == null || (now != null && now.videoId == id && exo.playbackState != Player.STATE_IDLE)) {
            // Opened again from the notification, or on the video already playing
            controls.show(muted = exo.volume == 0f, speed = exo.playbackParameters.speed)
            if (now == null) finish() else {
                if (start >= 0) exo.seekTo(start)
                showNow()
            }
            return
        }
        // The player outlives this screen: muted once, it kept every later video silent with the audio icon on
        exo.volume = 1f
        controls.show(muted = false, speed = exo.playbackParameters.speed)
        YtPlayerService.savePosition()
        YtPlayerService.now = YtPlayerService.Now(
            id,
            intent.getStringExtra(EXTRA_TITLE).orEmpty(),
            intent.getStringExtra(EXTRA_CHANNEL).orEmpty(),
            intent.getStringExtra(EXTRA_CHANNEL_ID).orEmpty(),
            audio = intent.getStringExtra(EXTRA_AUDIO).orEmpty(),
            image = intent.getStringExtra(EXTRA_IMAGE).orEmpty()
        )
        restart()
        zoom.reset()
        setChrome(false)
        showNow()
        // From where it was left the last time
        load(if (start >= 0) start else YtStore.position(this, id))
    }

    private fun restart() {
        val saved = YtStore.path(this)
        mode = saved % 10
        clientFrom = saved / 10
        fromSaved = saved != 0
        played = false
        tried.clear()
    }

    /** What the player was refused, in the few words that tell one case from another. */
    private fun reason(error: Throwable): String {
        var cause: Throwable? = error
        var last = error
        while (cause != null) {
            if (cause is HttpDataSource.InvalidResponseCodeException) return "HTTP " + cause.responseCode
            last = cause
            cause = cause.cause
        }
        return last.javaClass.simpleName + (last.message?.let { ": " + it.take(80) } ?: "")
    }

    private fun modes(streams: YtStreams): List<Int> = listOfNotNull(
        0.takeIf { streams.videos.isNotEmpty() && streams.audioUrl != null && !streams.live },
        1.takeIf { streams.muxedUrl != null && !streams.live },
        2.takeIf { streams.hlsUrl != null }
    )

    // ---- loading and playing ----

    private fun load(position: Long) {
        val now = YtPlayerService.now ?: return
        val exo = player ?: return
        loading?.cancel()
        statusView.isVisible = false
        spinner.isVisible = true
        exo.stop()
        if (now.isEpisode) {
            playEpisode(now, position)
            return
        }
        YouTubeApi.prepare(this)
        loading = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { YouTubeApi.streams(now.videoId, clientFrom) } }
            YouTubeApi.visitor?.let { YtStore.setVisitor(this@YtPlayerActivity, it) }
            if (YtPlayerService.now !== now) return@launch
            spinner.isVisible = false
            val streams = result.getOrNull()
            if (streams == null) {
                showError((tried + listOfNotNull(result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() })).joinToString("\n")
                    .ifBlank { getString(R.string.ml_yt_no_streams) })
                return@launch
            }
            now.streams = streams
            if (now.title.isBlank()) now.title = streams.title
            if (now.author.isBlank()) now.author = streams.author
            if (now.channelId.isBlank()) now.channelId = streams.channelId
            showNow()
            play(position)
        }
    }

    /** An episode of a podcast: one file of sound, from the phone when it was downloaded, else from its address. */
    private fun playEpisode(now: YtPlayerService.Now, position: Long) {
        val exo = player ?: return
        spinner.isVisible = false
        statusView.isVisible = false
        val local = PodcastDownloads.local(this, now.videoId)
        val uri = if (local != null) Uri.fromFile(local) else Uri.parse(now.audio)
        val http = DefaultHttpDataSource.Factory().setUserAgent("MinimaLauncher/1.0 (podcast player)").setAllowCrossProtocolRedirects(true)
        val meta = MediaMetadata.Builder().setTitle(now.title).setArtist(now.author)
        if (now.image.isNotBlank()) meta.setArtworkUri(Uri.parse(now.image))
        val item = MediaItem.Builder().setUri(uri).setMediaId(now.videoId).setMediaMetadata(meta.build()).build()
        val source = ProgressiveMediaSource.Factory(DefaultDataSource.Factory(this, http)).createMediaSource(item)
        if (position <= 0) exo.setMediaSource(source) else exo.setMediaSource(source, position)
        exo.prepare()
        exo.playWhenReady = true
    }

    private fun play(position: Long) {
        val now = YtPlayerService.now ?: return
        val streams = now.streams ?: return
        val exo = player ?: return
        val plain = DefaultHttpDataSource.Factory().setUserAgent(streams.userAgent).setAllowCrossProtocolRedirects(true)
        // Whole files are asked a piece at a time: asked in one go they are slowed down or refused
        val http = DataSource.Factory { YtChunkedDataSource(plain.createDataSource()) }
        val meta = MediaMetadata.Builder()
            .setTitle(now.title)
            .setArtist(now.author)
            .setArtworkUri(Uri.parse("https://i.ytimg.com/vi/${now.videoId}/hqdefault.jpg"))
            .build()
        fun item(url: String) = MediaItem.Builder().setUri(url).setMediaId(now.videoId).setMediaMetadata(meta).build()
        fun progressive(url: String) = ProgressiveMediaSource.Factory(http).createMediaSource(item(url))

        val video = chosen(streams)
        val audio = streams.audioUrl
        val use = modes(streams).firstOrNull { it >= mode }
        val source: MediaSource = when {
            use == 0 && video != null && audio != null -> MergingMediaSource(progressive(video.second), progressive(audio))
            use == 1 && streams.muxedUrl != null -> progressive(streams.muxedUrl)
            use == 2 && streams.hlsUrl != null -> HlsMediaSource.Factory(plain).createMediaSource(item(streams.hlsUrl))
            else -> {
                // The way remembered is gone from these streams (YouTube dropped it): the next one, not an error
                tried.add(streams.client + "/" + mode + " -")
                tryNext(streams, position)
                return
            }
        }
        usedMode = use ?: 0
        statusView.isVisible = false
        if (streams.live || position <= 0) exo.setMediaSource(source) else exo.setMediaSource(source, position)
        exo.prepare()
        exo.playWhenReady = true
    }

    /** The video stream for the height asked for: that one, or the nearest under it. */
    private fun chosen(streams: YtStreams): Pair<Int, String>? {
        val max = YtStore.maxHeight(this)
        return streams.videos.firstOrNull { it.first <= max } ?: streams.videos.lastOrNull()
    }

    private fun showNow() {
        val now = YtPlayerService.now ?: return
        setTool(favButton, if (YtStore.isFavorite(this, now.videoId)) R.drawable.ic_m_star_filled else R.drawable.ic_m_star, getString(R.string.ml_yt_favorites))
        setTool(laterButton, if (YtStore.isLater(this, now.videoId)) R.drawable.ic_m_check else R.drawable.ic_m_timer,
            getString(if (now.isEpisode) R.string.ml_pod_later else R.string.ml_yt_later))
        val saving = TubeExport.state(now.videoId)
        exportView.text = saving
        exportView.isVisible = saving != null
        titleView.text = now.title
        // An episode has no picture to float or to play without: its cover takes the place of the video
        pipChip.isVisible = canPip && !now.isEpisode
        audioChip.isVisible = !now.isEpisode
        artView.isVisible = now.isEpisode
        if (now.isEpisode) YtImages.load(artView, now.image)

        // The channel: its picture when it is followed, else its initials; a tap opens it
        channelView.text = now.author
        channelRow.isVisible = now.author.isNotBlank()
        val followed = now.channelId.isNotBlank() && YtStore.isSubscribed(this, now.channelId)
        followChip.isVisible = now.channelId.isNotBlank()
        followChip.text = getString(if (followed) R.string.ml_yt_subscribed else R.string.ml_yt_subscribe)
        val avatar = if (followed) (YtStore.subscriptions(this) + YtStore.podcasts(this)).firstOrNull { it.id == now.channelId }?.avatar.orEmpty() else ""
        initialsView.text = initials(now.author)
        avatarView.isVisible = avatar.isNotBlank()
        if (avatar.isNotBlank()) YtImages.load(avatarView, avatar)

        val streams = now.streams
        val video = streams?.let { chosen(it) }
        qualityChip.isVisible = streams != null && !streams.live && streams.videos.size > 1 && video != null
        if (video != null) qualityValue.text = getString(R.string.ml_yt_quality, video.first) + " \u25BE"
        val anyPlayback = qualityChip.isVisible || pipChip.isVisible || audioChip.isVisible
        playbackTitle.isVisible = anyPlayback
        playbackRow.isVisible = anyPlayback

        // How many saw it, when it came out, how long it is
        val meta = ArrayList<String>()
        if (streams != null) {
            if (streams.views >= 0) meta += getString(R.string.ml_yt_views, NumberFormat.getIntegerInstance().format(streams.views))
            if (streams.published.length == 10) runCatching {
                val time = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(streams.published)!!.time
                meta += DateUtils.getRelativeTimeSpanString(time, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS).toString()
            }
            if (streams.live) meta += getString(R.string.ml_yt_live) else if (streams.seconds > 0) meta += clock(streams.seconds)
        }
        metaView.text = meta.joinToString(" \u00B7 ")
        metaView.isVisible = meta.isNotEmpty()

        val description = streams?.description.orEmpty().trim()
        descCard.isVisible = description.isNotBlank()
        if (descFor != now.videoId + description) {
            descFor = now.videoId + description
            descOpen = false
            descView.text = described(description)
            descView.maxLines = DESC_LINES
            descMore.text = getString(R.string.ml_yt_show_more)
            descMore.isVisible = false
            descView.post { descMore.isVisible = (descView.layout?.lineCount ?: 0) > DESC_LINES }
        }
    }

    /** The words of the video with its links and its moments (12:34) that can be touched: a moment jumps there. */
    private fun described(text: String): CharSequence {
        val out = SpannableString(text)
        Linkify.addLinks(out, Linkify.WEB_URLS)
        Regex("""(?<![\d:])(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?![\d:])""").findAll(text).forEach { m ->
            val h = m.groupValues[1].toLongOrNull() ?: 0
            val ms = ((h * 60 + m.groupValues[2].toLong()) * 60 + m.groupValues[3].toLong()) * 1000
            out.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) {
                    player?.seekTo(ms)
                    if (player?.isPlaying != true) transport.start()
                    infoScroll.smoothScrollTo(0, 0)
                }
                override fun updateDrawState(ds: TextPaint) {
                    ds.color = UiKit.primary(this@YtPlayerActivity)
                    ds.isUnderlineText = true
                }
            }, m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return out
    }

    private fun clock(seconds: Long): String {
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
    }

    private fun initials(name: String) =
        name.split(' ').filter { it.isNotBlank() && it[0].isLetterOrDigit() }.take(2).joinToString("") { it.take(1).uppercase() }

    // ---- sharing ----

    /** The address of what is playing: the short link of the video (from [ms] when given), or the file of an episode. */
    private fun linkOf(now: YtPlayerService.Now, ms: Long = 0): String =
        if (now.isEpisode) now.audio
        else "https://youtu.be/" + now.videoId + (if (ms >= 1000) "?t=" + ms / 1000 else "")

    private fun copy(text: String) {
        val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clip.setPrimaryClip(ClipData.newPlainText(YtPlayerService.now?.title.orEmpty(), text))
        // From Android 13 the system shows what was copied by itself
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(this, R.string.ml_yt_link_copied, Toast.LENGTH_SHORT).show()
    }

    private fun sendText(text: String) {
        val now = YtPlayerService.now ?: return
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text)
            .putExtra(Intent.EXTRA_SUBJECT, now.title)
        runCatching { startActivity(Intent.createChooser(send, getString(R.string.ml_yt_share))) }
    }

    /** Share: to an app with the system's sheet, from the point reached, the link alone or with the title, or to YouTube. */
    private fun share() {
        val now = YtPlayerService.now ?: return
        if (now.isEpisode) {
            sendText(now.title + "\n" + linkOf(now))
            return
        }
        val at = player?.currentPosition ?: 0
        val atLabel = clock(at / 1000)
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.ml_yt_share_app) to { sendText(now.title + "\n" + linkOf(now)) }
        if (at >= 1000) {
            items += getString(R.string.ml_yt_share_at, atLabel) to { sendText(now.title + "\n" + linkOf(now, at)) }
            items += getString(R.string.ml_yt_copy_at, atLabel) to { copy(linkOf(now, at)) }
        }
        items += getString(R.string.ml_yt_copy_title_link) to { copy(now.title + "\n" + linkOf(now)) }
        items += getString(R.string.ml_yt_open_youtube) to { openInYouTube(now, at) }
        AlertDialog.Builder(this)
            .setTitle(R.string.ml_yt_share)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    private fun openInYouTube(now: YtPlayerService.Now, at: Long) {
        val uri = Uri.parse("https://www.youtube.com/watch?v=" + now.videoId + (if (at >= 1000) "&t=" + at / 1000 + "s" else ""))
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.youtube").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            player?.pause()
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.ml_yt_no_youtube, Toast.LENGTH_SHORT).show()
        }
    }

    /** Download: a copy as a file where the picker says; for an episode also its place on the phone. */
    private fun chooseDownload() {
        val now = YtPlayerService.now ?: return
        val items = ArrayList<Pair<String, () -> Unit>>()
        if (now.isEpisode) {
            items += getString(R.string.ml_pod_save_file) to { askWhere(TubeExport.EPISODE) }
            items += getString(
                when {
                    PodcastDownloads.isDownloaded(this, now.videoId) -> R.string.ml_pod_download_delete
                    PodcastDownloads.isDownloading(this, now.videoId) -> R.string.ml_pod_download_stop
                    else -> R.string.ml_pod_download
                }
            ) to { toggleOffline() }
        } else {
            items += getString(R.string.ml_yt_save_mp4) to { askWhere(TubeExport.VIDEO) }
            items += getString(R.string.ml_yt_save_audio) to { askWhere(TubeExport.AUDIO) }
        }
        AlertDialog.Builder(this)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    private fun toggleFollow() {
        val now = YtPlayerService.now ?: return
        if (now.channelId.isBlank()) return
        if (YtStore.isSubscribed(this, now.channelId)) {
            AlertDialog.Builder(this)
                .setMessage(getString(R.string.ml_yt_remove_q, now.author))
                .setPositiveButton(R.string.ml_yt_remove) { _, _ ->
                    YtStore.unsubscribe(this, now.channelId)
                    showNow()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        } else {
            YtStore.subscribe(this, YtChannel(now.channelId, now.author, ""))
            showNow()
        }
    }

    private fun openChannel() {
        val now = YtPlayerService.now ?: return
        if (now.channelId.isBlank()) return
        startActivity(YouTubeActivity.channelIntent(this, YtChannel(now.channelId, now.author, "")))
        if (player?.isPlaying == true) enterPip()
    }

    private fun showError(message: String?) {
        spinner.isVisible = false
        statusView.text = listOfNotNull(getString(R.string.ml_yt_error), message?.takeIf { it.isNotBlank() }).joinToString("\n")
        statusView.isVisible = true
    }

    private fun chooseQuality() {
        val streams = YtPlayerService.now?.streams ?: return
        val heights = streams.videos.map { it.first }
        AlertDialog.Builder(this)
            .setItems(heights.map { "${it}p" }.toTypedArray()) { _, which ->
                YtStore.setMaxHeight(this, heights[which])
                restart()
                showNow()
                play(player?.currentPosition ?: 0)
            }
            .show()
    }

    /**
     * No picture is fetched while nobody can see it, but only after a while out of sight: turning the
     * picture off or on makes the player load again, with a moment of silence, and a quick look at
     * another app and back should not cost that.
     */
    private fun showVideo(show: Boolean) {
        idle.removeCallbacks(dropVideo)
        if (!show) {
            idle.postDelayed(dropVideo, VIDEO_OFF_AFTER_MS)
            return
        }
        val exo = player ?: return
        if (C.TRACK_TYPE_VIDEO in exo.trackSelectionParameters.disabledTrackTypes)
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false).build()
    }

    /** Back to the list of videos (the search included), the video going on in its floating window. */
    private fun backToList() {
        runCatching { startActivity(Intent(this, YouTubeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        if (player?.isPlaying == true) enterPip()
    }

    // ---- floating window and background ----

    @RequiresApi(Build.VERSION_CODES.O)
    private fun pipParams(): PictureInPictureParams {
        val size = player?.videoSize
        val ratio = if (size != null && size.width > 0 && size.height > 0) size.width.toFloat() / size.height else 16f / 9
        // The system refuses anything outside these proportions
        val safe = ratio.coerceIn(0.42f, 2.38f)
        val builder = PictureInPictureParams.Builder().setAspectRatio(Rational((safe * 1000).toInt(), 1000))
        // The buttons of the floating window: pause / play, and close it keeping the sound
        val playing = transport.isPlaying
        builder.setActions(
            listOf(
                pipAction(if (playing) R.drawable.ic_m_pause else R.drawable.ic_m_play, getString(R.string.ml_player_play_pause), ACTION_PIP_TOGGLE, 1),
                pipAction(R.drawable.ic_m_audio, getString(R.string.ml_yt_background), ACTION_PIP_AUDIO, 2)
            )
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(player?.isPlaying == true && !leavingForAudio && YtPlayerService.now?.isEpisode != true)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun pipAction(icon: Int, label: String, action: String, code: Int) = RemoteAction(
        Icon.createWithResource(this, icon), label, label,
        PendingIntent.getBroadcast(this, code, Intent(action).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE)
    )

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_PIP_TOGGLE -> if (transport.isPlaying) transport.pause() else transport.start()
                ACTION_PIP_AUDIO -> {
                    // The window goes, the service keeps playing: the notification brings the video back
                    leavingForAudio = true
                    showVideo(false)
                    finish()
                }
            }
        }
    }

    private fun updatePip() {
        if (!canPip || Build.VERSION.SDK_INT < Build.VERSION_CODES.O || isFinishing || isDestroyed) return
        runCatching { setPictureInPictureParams(pipParams()) }
    }

    private fun enterPip(): Boolean {
        if (YtPlayerService.now?.isEpisode == true) return false
        if (!canPip || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return runCatching { enterPictureInPictureMode(pipParams()) }.getOrDefault(false)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // From Android 12 the system does it by itself (see pipParams), also with the home gesture
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && player?.isPlaying == true && !leavingForAudio && YtPlayerService.now?.isEpisode != true) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            chromeVisible = false
            controls.hideNow()
            fullButton.isVisible = false
        }
        zoom.reset()
        applyLayout()
        // Out of the floating window without coming back to the screen: it was closed
        if (!isInPictureInPictureMode && lifecycle.currentState == Lifecycle.State.CREATED && !leavingForAudio && !isFinishing) {
            player?.pause()
            finish()
        }
    }

    /**
     * The player is a task of its own: finished alone it would give way to home. Opened from Tube's
     * list, back brings that list to the front again, as it was.
     */
    private fun leave() {
        if (intent?.getBooleanExtra(EXTRA_FROM_LIST, false) == true) {
            runCatching { startActivity(Intent(this, YouTubeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        finish()
    }

    private fun playInBackground() {
        leavingForAudio = true
        updatePip()
        moveTaskToBack(true)
    }

    override fun onStart() {
        super.onStart()
        leavingForAudio = false
        TubeExport.onChange = { showNow() }
        showNow()
        rotation?.let { if (it.canDetectOrientation()) it.enable() }
        showVideo(true)
        updatePip()
    }

    override fun onStop() {
        super.onStop()
        TubeExport.onChange = null
        rotation?.disable()
        if (!inPip) showVideo(false)
    }

    /** The screen stays on while a video plays (buffering included); a podcast is only listened to, so it may sleep. */
    private fun updateAwake() {
        playerView.keepScreenOn = transport.isPlaying && YtPlayerService.now?.isEpisode != true
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(pipReceiver) }
        loading?.cancel()
        playerView.player = null
        player?.let { exo ->
            exo.removeListener(listener)
            // Closed with back, or while paused: nothing is left to listen to, so the notification goes too
            if (isFinishing && (closing || !exo.isPlaying) && !leavingForAudio) {
                exo.stop()
                exo.clearMediaItems()
                YtPlayerService.now = null
            }
        }
        player = null
        controller?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onDestroy()
    }

    // ---- layout ----

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        zoom.reset()
        applyLayout()
    }

    // ---- controls: a tap shows or hides them, and they hide by themselves while the video plays ----

    private fun setChrome(show: Boolean) {
        frame.removeCallbacks(hideChrome)
        chromeVisible = show
        controls.setShown(show)
        fullButton.isVisible = show
        if (show) scheduleHide()
    }

    private fun scheduleHide() {
        frame.removeCallbacks(hideChrome)
        frame.postDelayed(hideChrome, HIDE_DELAY_MS)
    }

    /** Shows [text] for a moment over the video, at the side given by [horizontal] (double tap, long press). */
    private fun flash(text: String, horizontal: Int) {
        seekLabel.text = text
        (seekLabel.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = Gravity.CENTER_VERTICAL or horizontal
            marginStart = 32.dpToPx()
            marginEnd = 32.dpToPx()
        }
        seekLabel.requestLayout()
        seekLabel.animate().cancel()
        seekLabel.alpha = 1f
        seekLabel.isVisible = true
        seekLabel.animate().alpha(0f).setStartDelay(500).setDuration(300)
            .withEndAction { seekLabel.isVisible = false }.start()
    }

    private fun toggleFullScreen() {
        requestedOrientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    /** Upright: the video 16:9 on top and the title under it. On its side or floating: the video alone. */
    private fun applyLayout() {
        val full = inPip || resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        infoScroll.isVisible = !full
        backButton.isVisible = !full
        frame.layoutParams = if (full) LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, resources.displayMetrics.widthPixels * 9 / 16)
        val bars = WindowInsetsControllerCompat(window, root)
        if (full && !inPip) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
        } else bars.show(WindowInsetsCompat.Type.systemBars())
    }

    private fun buildLayout() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        frame = FrameLayout(this)
        playerView = PlayerView(this).apply {
            setBackgroundColor(Color.BLACK)
            setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
            useController = false
        }
        frame.addView(playerView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        artView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
            isVisible = false
        }
        frame.addView(artView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Feedback of a double-tap seek ("-10 s" / "+10 s") and of a long press
        seekLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
            val p = 14.dpToPx()
            setPadding(p, p / 2, p, p / 2)
            background = GradientDrawable().apply {
                cornerRadius = 24.dpToPx().toFloat()
                setColor(0x99000000.toInt())
            }
            isVisible = false
        }
        frame.addView(seekLabel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
        controls = VideoControls(this, transport, onActivity = { scheduleHide() }, onPlay = { setChrome(false) })
        frame.addView(controls, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        fullButton = UiKit.iconButton(this, R.drawable.ic_m_resize, getString(R.string.ml_yt_fullscreen), Color.WHITE) {
            toggleFullScreen()
            scheduleHide()
        }.apply { isVisible = false }
        frame.addView(fullButton, FrameLayout.LayoutParams(44.dpToPx(), 44.dpToPx(), Gravity.TOP or Gravity.END))
        zoom = VideoZoom(frame, playerView)
        // Tap: show / hide the controls; double tap on the right / left half: forward / back 10 s;
        // long press: pause / play; two fingers: zoom
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (player != null && !inPip) setChrome(!chromeVisible)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val duration = transport.duration
                if (duration <= 0) return false
                val forward = e.x >= frame.width / 2f
                transport.seekTo((transport.position + if (forward) SEEK_STEP_MS else -SEEK_STEP_MS).coerceIn(0, duration))
                controls.refresh()
                flash(if (forward) "+10 s  \u00BB" else "\u00AB  -10 s", if (forward) Gravity.END else Gravity.START)
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (transport.duration <= 0) return
                frame.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                val pausing = transport.isPlaying
                controls.togglePlay()
                flash(if (pausing) "\u275A\u275A" else "\u25B6", Gravity.CENTER_HORIZONTAL)
            }
        })
        frame.setOnTouchListener { _, ev ->
            zoom.onTouch(ev)
            gestures.onTouchEvent(ev)
            true
        }
        spinner = ProgressBar(this).apply { isVisible = false }
        frame.addView(spinner, FrameLayout.LayoutParams(48.dpToPx(), 48.dpToPx(), Gravity.CENTER))
        // Back to the search and the lists, without stopping what plays
        backButton = UiKit.iconButton(this, R.drawable.ic_m_arrow_back, getString(R.string.ml_cal_back), Color.WHITE) { backToList() }.apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x66000000)
            }
        }
        frame.addView(backButton, FrameLayout.LayoutParams(40.dpToPx(), 40.dpToPx(), Gravity.TOP or Gravity.START).apply {
            setMargins(8.dpToPx(), 8.dpToPx(), 0, 0)
        })
        root.addView(frame)

        info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, 24.dpToPx())
        }
        val side = 18.dpToPx()
        titleView = TextView(this).apply {
            textSize = 19f
            setTextColor(UiKit.primary(this@YtPlayerActivity))
            setTypeface(typeface, Typeface.BOLD)
            setLineSpacing(0f, 1.1f)
            setPadding(side, 16.dpToPx(), side, 0)
            maxLines = 4
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        metaView = TextView(this).apply {
            textSize = 13f
            setTextColor(UiKit.secondary(this@YtPlayerActivity))
            setPadding(side, 6.dpToPx(), side, 0)
            isVisible = false
        }
        info.addView(titleView)
        info.addView(metaView)

        // The channel: picture, name and "go to the channel" open it; on the right, follow it
        channelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(side, 12.dpToPx(), side, 12.dpToPx())
        }
        val toChannel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = 48.dpToPx()
            background = UiKit.ripple(this@YtPlayerActivity)
            isClickable = true
            isFocusable = true
            setOnClickListener { openChannel() }
        }
        val avatarBox = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(UiKit.card(this@YtPlayerActivity))
                setStroke(1.dpToPx(), UiKit.line(this@YtPlayerActivity))
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        initialsView = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(UiKit.primary(this@YtPlayerActivity))
            setTypeface(typeface, Typeface.BOLD)
        }
        avatarView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            isVisible = false
        }
        avatarBox.addView(initialsView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        avatarBox.addView(avatarView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        toChannel.addView(avatarBox, LinearLayout.LayoutParams(40.dpToPx(), 40.dpToPx()).apply { marginEnd = 12.dpToPx() })
        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        channelView = TextView(this).apply {
            textSize = 15f
            setTextColor(UiKit.primary(this@YtPlayerActivity))
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        names.addView(channelView)
        names.addView(TextView(this).apply {
            textSize = 12f
            setTextColor(UiKit.secondary(this@YtPlayerActivity))
            text = getString(R.string.ml_yt_go_channel)
        })
        toChannel.addView(names, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        channelRow.addView(toChannel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        followChip = chip("") { toggleFollow() }.apply {
            (layoutParams as LinearLayout.LayoutParams).apply {
                marginEnd = 0
                marginStart = 12.dpToPx()
            }
            minHeight = 40.dpToPx()
        }
        channelRow.addView(followChip)
        info.addView(divider())
        info.addView(channelRow)
        info.addView(divider())

        // The actions on the video, icon over label as in a toolbar
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(8.dpToPx(), 8.dpToPx(), 8.dpToPx(), 8.dpToPx())
        }
        fun action(view: View) = actions.addView(view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        action(UiKit.toolButton(this, R.drawable.ic_m_share, getString(R.string.ml_yt_share)) { share() })
        action(UiKit.toolButton(this, R.drawable.ic_m_link, getString(R.string.ml_yt_copy_link)) {
            YtPlayerService.now?.let { copy(linkOf(it)) }
        })
        favButton = UiKit.toolButton(this, R.drawable.ic_m_star, getString(R.string.ml_yt_favorites)) {
            val now = YtPlayerService.now ?: return@toolButton
            YtStore.setFavorite(this, now.asVideo(), !YtStore.isFavorite(this, now.videoId))
            showNow()
        }
        action(favButton)
        laterButton = UiKit.toolButton(this, R.drawable.ic_m_timer, getString(R.string.ml_yt_later)) {
            val now = YtPlayerService.now ?: return@toolButton
            YtStore.setLater(this, now.asVideo(), !YtStore.isLater(this, now.videoId))
            showNow()
        }
        action(laterButton)
        action(UiKit.toolButton(this, R.drawable.ic_m_download, getString(R.string.ml_yt_download)) { chooseDownload() })
        info.addView(actions)
        info.addView(divider())

        // Playback: quality, floating window, sound only
        playbackTitle = section(getString(R.string.ml_yt_playback))
        info.addView(playbackTitle)
        playbackRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(side - 4.dpToPx(), 0, side - 4.dpToPx(), 0)
        }
        qualityValue = TextView(this)
        qualityChip = card(null, getString(R.string.ml_yt_quality_label), qualityValue) { chooseQuality() }.apply { isVisible = false }
        pipChip = card(R.drawable.ic_m_tab, getString(R.string.ml_yt_pip), null) { enterPip() }.apply { isVisible = canPip }
        audioChip = card(R.drawable.ic_m_audio, getString(R.string.ml_yt_background), null) { playInBackground() }
        for (c in listOf(qualityChip, pipChip, audioChip)) playbackRow.addView(c, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
            marginStart = 4.dpToPx()
            marginEnd = 4.dpToPx()
        })
        info.addView(playbackRow)

        // The description: folded to a few lines, its links and moments can be touched
        descCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.border(this@YtPlayerActivity, 14, UiKit.card(this@YtPlayerActivity))
            setPadding(14.dpToPx(), 12.dpToPx(), 14.dpToPx(), 6.dpToPx())
            isVisible = false
        }
        descCard.addView(section(getString(R.string.ml_yt_description)).apply { setPadding(0, 0, 0, 8.dpToPx()) })
        descView = TextView(this).apply {
            textSize = 14f
            setLineSpacing(0f, 1.15f)
            setTextColor(UiKit.primary(this@YtPlayerActivity))
            setLinkTextColor(UiKit.primary(this@YtPlayerActivity))
            movementMethod = LinkMovementMethod.getInstance()
            maxLines = DESC_LINES
        }
        descCard.addView(descView)
        descMore = TextView(this).apply {
            textSize = 13f
            setTextColor(UiKit.primary(this@YtPlayerActivity))
            setTypeface(typeface, Typeface.BOLD)
            minHeight = 44.dpToPx()
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.ripple(this@YtPlayerActivity)
            isVisible = false
            setOnClickListener {
                descOpen = !descOpen
                descView.maxLines = if (descOpen) Int.MAX_VALUE else DESC_LINES
                text = getString(if (descOpen) R.string.ml_yt_show_less else R.string.ml_yt_show_more)
            }
        }
        descCard.addView(descMore, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        info.addView(descCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(side, 20.dpToPx(), side, 0)
        })

        statusView = TextView(this).apply {
            textSize = 14f
            setTextColor(UiKit.secondary(this@YtPlayerActivity))
            background = UiKit.border(this@YtPlayerActivity, 14)
            setPadding(14.dpToPx(), 12.dpToPx(), 14.dpToPx(), 12.dpToPx())
            isVisible = false
            setOnClickListener {
                restart()
                load(0)
            }
        }
        exportView = TextView(this).apply {
            textSize = 13f
            setTextColor(UiKit.secondary(this@YtPlayerActivity))
            setPadding(side, 12.dpToPx(), side, 0)
            isVisible = false
        }
        info.addView(exportView)
        info.addView(statusView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(side, 16.dpToPx(), side, 0)
        })
        infoScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(info, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        root.addView(infoScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(UiKit.line(this@YtPlayerActivity))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    }

    /** The small title of a group of the page ("PLAYBACK"). */
    private fun section(label: String) = TextView(this).apply {
        text = label.uppercase()
        textSize = 11.5f
        letterSpacing = 0.08f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(UiKit.secondary(this@YtPlayerActivity))
        setPadding(18.dpToPx(), 18.dpToPx(), 18.dpToPx(), 10.dpToPx())
    }

    /** A tile of the playback group: an icon or a small label over its name. */
    private fun card(icon: Int?, label: String, value: TextView?, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = UiKit.border(this@YtPlayerActivity, 14, UiKit.card(this@YtPlayerActivity))
        foreground = UiKit.ripple(this@YtPlayerActivity)
        setPadding(12.dpToPx(), 12.dpToPx(), 10.dpToPx(), 12.dpToPx())
        minimumHeight = 64.dpToPx()
        isClickable = true
        isFocusable = true
        contentDescription = label
        setOnClickListener { onClick() }
        if (icon != null) addView(UiKit.icon(this@YtPlayerActivity, icon, sizeDp = 20))
        addView(TextView(this@YtPlayerActivity).apply {
            text = label
            textSize = if (value != null) 11.5f else 13f
            setTextColor(if (value != null) UiKit.secondary(this@YtPlayerActivity) else UiKit.primary(this@YtPlayerActivity))
            setPadding(0, if (icon != null) 6.dpToPx() else 0, 0, 0)
        })
        if (value != null) addView(value.apply {
            textSize = 15f
            setTextColor(UiKit.primary(this@YtPlayerActivity))
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 2.dpToPx(), 0, 0)
        })
    }

    /** Changes the icon and the label of a [UiKit.toolButton]. */
    private fun setTool(tool: LinearLayout, icon: Int, label: String) {
        (tool.getChildAt(0) as? ImageView)?.setImageResource(icon)
        (tool.getChildAt(1) as? TextView)?.text = label
        tool.contentDescription = label
    }

    private fun chip(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 13f
        setTextColor(UiKit.primary(this@YtPlayerActivity))
        gravity = Gravity.CENTER
        background = UiKit.border(this@YtPlayerActivity, 15)
        setPadding(14.dpToPx(), 7.dpToPx(), 14.dpToPx(), 7.dpToPx())
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = 8.dpToPx()
        }
    }

    companion object {
        private const val SEEK_STEP_MS = 10_000
        private const val VIDEO_OFF_AFTER_MS = 30_000L
        private val idle = Handler(Looper.getMainLooper())

        /** The picture off, on the player of the service: it may run after this screen is gone. */
        private val dropVideo = Runnable {
            val exo = YtPlayerService.player ?: return@Runnable
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        }
        private const val DESC_LINES = 4
        private const val ACTION_PIP_TOGGLE = "app.olauncher.tube.PIP_TOGGLE"
        private const val ACTION_PIP_AUDIO = "app.olauncher.tube.PIP_AUDIO"
        private const val HIDE_DELAY_MS = 3_000L
        private const val EXTRA_ID = "video_id"
        private const val EXTRA_AUDIO = "audio"
        private const val EXTRA_IMAGE = "image"
        private const val EXTRA_START = "start"
        private const val EXTRA_FROM_LIST = "from_list"

        /** A video named by a link alone (opened from a browser): its title comes with its streams. */
        fun linkIntent(ctx: Context, videoId: String, startMs: Long): Intent = Intent(ctx, YtPlayerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_ID, videoId)
            .putExtra(EXTRA_START, startMs)
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_CHANNEL = "channel"
        private const val EXTRA_CHANNEL_ID = "channel_id"

        /** Back to the video the service is playing (the "now playing" bar of the list). */
        fun resumeIntent(ctx: Context, fromList: Boolean = false): Intent = Intent(ctx, YtPlayerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_FROM_LIST, fromList)

        fun intent(ctx: Context, video: YtVideo): Intent = Intent(ctx, YtPlayerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_FROM_LIST, true)
            .putExtra(EXTRA_ID, video.id)
            .putExtra(EXTRA_TITLE, video.title)
            .putExtra(EXTRA_CHANNEL, video.channel)
            .putExtra(EXTRA_CHANNEL_ID, video.channelId)
            .putExtra(EXTRA_AUDIO, video.audio)
            .putExtra(EXTRA_IMAGE, video.image)
    }
}
