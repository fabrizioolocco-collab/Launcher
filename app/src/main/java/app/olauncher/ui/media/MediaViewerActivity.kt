package app.olauncher.ui.media

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.text.format.DateFormat
import android.text.format.Formatter
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import app.olauncher.R
import app.olauncher.helper.MediaThumbnails
import app.olauncher.helper.MenuEntry
import app.olauncher.helper.dpToPx
import app.olauncher.helper.showConfirmDialog
import app.olauncher.helper.showMenuDialog
import app.olauncher.helper.showTextDialog
import app.olauncher.helper.showToast
import app.olauncher.ui.UiKit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Built-in photo and video viewer: swipe between the media of a folder (newest first), pinch and
 * double-tap zoom on photos ([ZoomImageView]), video playback with [VideoControls] in the middle (double tap
 * on the right / left half: forward / back 10 s, long press: pause / play, pinch: [VideoZoom]). A tap shows or hides the top bar (share, edit, delete,
 * details) and the video controls, which hide by themselves while the video plays. Alternative to the gallery app, see Prefs.builtInViewer.
 */
class MediaViewerActivity : AppCompatActivity() {

    private var media: List<File> = emptyList()
    private lateinit var pager: RecyclerView
    private lateinit var topBar: LinearLayout
    private lateinit var title: TextView
    private lateinit var counter: TextView
    private var chromeVisible = true
    private var current = 0
    /** The folders swiped through (one, or those of the home gallery). */
    private var dirs: List<File> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val start = File(intent.getStringExtra(EXTRA_PATH) ?: run { finish(); return })
        val dir = start.parentFile ?: run { finish(); return }
        // From the home gallery: the photos of all its folders; otherwise those of the file's folder
        dirs = intent.getStringArrayExtra(EXTRA_DIRS)?.map { File(it) } ?: listOf(dir)
        media = MediaThumbnails.mediaIn(dirs).ifEmpty { listOf(start) }
        current = media.indexOfFirst { it.absolutePath == start.absolutePath }.coerceAtLeast(0)

        // Turns with the phone even with the rotation locked (landscape videos, photos): only this screen,
        // the system setting is not touched, so leaving it everything is as before
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        setContentView(buildLayout())
        pager.scrollToPosition(current)
        updateChrome()
    }

    private fun buildLayout(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        pager = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MediaViewerActivity, LinearLayoutManager.HORIZONTAL, false)
            adapter = PagesAdapter()
            overScrollMode = View.OVER_SCROLL_NEVER
            setHasFixedSize(true)
            // Keep neighbours ready so swipes don't wait for decoding
            setItemViewCacheSize(2)
        }
        PagerSnapHelper().attachToRecyclerView(pager)
        pager.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                if (newState != RecyclerView.SCROLL_STATE_IDLE) return
                val lm = rv.layoutManager as LinearLayoutManager
                val pos = lm.findFirstCompletelyVisibleItemPosition().takeIf { it >= 0 } ?: return
                if (pos != current) {
                    // Pause the video of the page we left
                    (lm.findViewByPosition(current) as? FrameLayout)?.let { stopVideo(it) }
                    current = pos
                    updateTitle()
                }
            }
        })
        root.addView(pager, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val bar = UiKit.appBar(this, "", onBack = { finish() }, actions = listOf(
            UiKit.iconButton(this, R.drawable.ic_m_share, getString(R.string.ml_explorer_share)) { share() },
            UiKit.iconButton(this, R.drawable.ic_m_text, getString(R.string.ml_ocr_title)) { readText() },
            UiKit.iconButton(this, R.drawable.ic_m_edit, getString(R.string.ml_todo_edit)) { edit() },
            UiKit.iconButton(this, R.drawable.ic_m_delete, getString(R.string.ml_explorer_delete)) { delete() },
            UiKit.iconButton(this, R.drawable.ic_m_info, getString(R.string.info)) { details() },
        ))
        topBar = bar.view
        title = bar.title
        counter = bar.subtitle
        title.ellipsize = TextUtils.TruncateAt.MIDDLE
        // Almost black, with only a short fade at its foot: over a see-through bar the name and the buttons
        // mixed with what the picture has there (a screenshot has its own writing at the top)
        topBar.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xF2000000.toInt(), 0xF2000000.toInt(), 0xF2000000.toInt(), 0xF2000000.toInt(), 0x00000000),
        )
        topBar.setPadding(4.dpToPx(), 8.dpToPx(), 4.dpToPx(), 20.dpToPx())
        ViewCompat.setOnApplyWindowInsetsListener(topBar) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(4.dpToPx() + bars.left, bars.top + 8.dpToPx(), 4.dpToPx() + bars.right, 20.dpToPx())
            insets
        }
        root.addView(topBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        updateTitle()
        return root
    }

    private fun updateTitle() {
        val file = media.getOrNull(current) ?: return
        title.text = file.name
        counter.text = "${current + 1} / ${media.size}"
        counter.isVisible = true
    }

    private fun toggleChrome() {
        chromeVisible = !chromeVisible
        updateChrome()
        if (chromeVisible) scheduleHide()
    }

    private fun currentPage() = pager.layoutManager?.findViewByPosition(current) as? FrameLayout

    private val hideChrome = Runnable {
        val video = currentPage()?.getChildAt(0) as? VideoView ?: return@Runnable
        if (chromeVisible && video.isPlaying) {
            chromeVisible = false
            updateChrome()
        }
    }

    /** Play pressed: the bar and the controls get out of the way at once. */
    private fun hideChromeNow() {
        pager.removeCallbacks(hideChrome)
        chromeVisible = false
        updateChrome()
    }

    /** While a video plays, the bar and its controls hide after a few seconds without use. */
    private fun scheduleHide() {
        pager.removeCallbacks(hideChrome)
        pager.postDelayed(hideChrome, HIDE_DELAY_MS)
    }

    private fun updateChrome() {
        topBar.animate().alpha(if (chromeVisible) 1f else 0f).setDuration(150).withEndAction {
            topBar.isVisible = chromeVisible
        }.start()
        if (chromeVisible) topBar.isVisible = true
        // The video controls follow, once playback has started (before, the poster has its play button)
        currentPage()?.let { page ->
            (page.getChildAt(3) as? VideoControls)?.setShown(chromeVisible && page.getChildAt(1)?.isVisible == false)
        }
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (chromeVisible) controller.show(WindowInsetsCompat.Type.systemBars()) else controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    // ---------------------------------------------------------------- actions

    private fun currentFile() = media.getOrNull(current)

    private fun uriFor(file: File): Uri = MediaThumbnails.mediaUris(this, file.parentFile ?: file)[file.absolutePath]
        ?: FileProvider.getUriForFile(this, "$packageName.files", file)

    private fun share() {
        val file = currentFile() ?: return
        val intent = Intent(Intent.ACTION_SEND).setType(MediaThumbnails.mimeOf(file.name) ?: "*/*")
            .putExtra(Intent.EXTRA_STREAM, uriFor(file)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(intent, file.name))
    }

    private val recognizer by lazy {
        com.google.mlkit.vision.text.TextRecognition.getClient(com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    /** The words written in the photo, recognised on the phone, to select and copy. */
    private fun readText() {
        val file = currentFile() ?: return
        if (MediaThumbnails.isVideo(file)) {
            showToast(getString(R.string.ml_ocr_photos_only))
            return
        }
        showToast(getString(R.string.ml_ocr_reading))
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) { decodeForScreen(file) }
            val text = if (bitmap == null) null else try {
                kotlinx.coroutines.suspendCancellableCoroutine<String> { c ->
                    recognizer.process(com.google.mlkit.vision.common.InputImage.fromBitmap(bitmap, 0))
                        .addOnSuccessListener { result ->
                            if (c.isActive) c.resumeWith(Result.success(result.textBlocks.joinToString("\n\n") { block -> block.lines.joinToString("\n") { it.text } }))
                        }
                        .addOnFailureListener { if (c.isActive) c.resumeWith(Result.failure(it)) }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                null
            }
            when {
                text == null -> showToast(getString(R.string.ml_explorer_failed, getString(R.string.ml_ocr_title)))
                text.isBlank() -> showToast(getString(R.string.ml_ocr_none))
                else -> showTextDialog(getString(R.string.ml_ocr_title), text, getString(R.string.ml_ocr_copy_all)) {
                    (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(android.content.ClipData.newPlainText(file.name, text))
                    showToast(getString(R.string.ml_copied))
                }
            }
        }
    }

    private fun edit() {
        val file = currentFile() ?: return
        if (MediaThumbnails.isVideo(file)) VideoEditActivity.open(this, file) else PhotoEditActivity.open(this, file)
    }

    private fun delete() {
        val file = currentFile() ?: return
        // Into the gallery's recycle bin, restorable for 30 days
        showConfirmDialog(
            getString(R.string.ml_trash_move),
            getString(R.string.ml_trash_move_confirm, file.name, app.olauncher.helper.MediaTrash.KEEP_DAYS),
            getString(R.string.ml_trash_move),
        ) {
            if (app.olauncher.helper.MediaTrash.moveToTrash(listOf(file)).isEmpty()) {
                showToast(getString(R.string.ml_explorer_failed, getString(R.string.ml_trash_move)))
                return@showConfirmDialog
            }
            MediaScannerConnection.scanFile(applicationContext, arrayOf(file.absolutePath), null, null)
            media = media.filterNot { it.absolutePath == file.absolutePath }
            if (media.isEmpty()) {
                finish()
                return@showConfirmDialog
            }
            current = current.coerceAtMost(media.lastIndex)
            pager.adapter?.notifyDataSetChanged()
            pager.scrollToPosition(current)
            updateTitle()
        }
    }

    private fun details() {
        val file = currentFile() ?: return
        lifecycleScope.launch {
            val lines = withContext(Dispatchers.IO) { detailsOf(file) }
            showMenuDialog(file.name, lines.map { MenuEntry(it) {} })
        }
    }

    private fun detailsOf(file: File): List<String> {
        val lines = mutableListOf(
            getString(R.string.ml_viewer_size, Formatter.formatShortFileSize(this, file.length())),
            getString(R.string.ml_viewer_date, DateFormat.getMediumDateFormat(this).format(file.lastModified()) + " " + DateFormat.getTimeFormat(this).format(file.lastModified())),
            getString(R.string.ml_viewer_path, file.absolutePath),
        )
        try {
            if (MediaThumbnails.isVideo(file)) {
                val r = android.media.MediaMetadataRetriever()
                r.setDataSource(file.absolutePath)
                val w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                val h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                val ms = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                r.release()
                lines.add(0, getString(R.string.ml_viewer_dimensions, "$w × $h"))
                lines.add(1, getString(R.string.ml_viewer_duration, formatDuration(ms)))
            } else {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, o)
                lines.add(0, getString(R.string.ml_viewer_dimensions, "${o.outWidth} × ${o.outHeight}"))
                val exif = ExifInterface(file.absolutePath)
                exif.getAttribute(ExifInterface.TAG_MODEL)?.let { lines.add(1, getString(R.string.ml_viewer_camera, it)) }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return lines
    }

    // ---------------------------------------------------------------- pages

    private fun stopVideo(page: FrameLayout) {
        (page.getChildAt(0) as? VideoView)?.let {
            it.stopPlayback()
            (it.tag as? VideoZoom)?.reset()
            page.getChildAt(1)?.isVisible = true
            (page.getChildAt(3) as? VideoControls)?.hideNow()
        }
    }

    /** Position of the video left open when the viewer went to the background, -1 if none. */
    private var resumeAt = -1
    private var resumePlaying = false

    override fun onPause() {
        super.onPause()
        val page = pager.layoutManager?.findViewByPosition(current) as? FrameLayout ?: return
        val video = page.getChildAt(0) as? VideoView ?: return
        if (page.getChildAt(1)?.isVisible == false) {
            // Playback started: remember where, to continue from there when back (not from the start)
            resumeAt = video.currentPosition
            resumePlaying = video.isPlaying
            video.pause()
        } else {
            stopVideo(page)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Turned: the pages change width, keep the one shown in place (not half of two) at normal size
        currentPage()?.let { ((it.getChildAt(0) as? VideoView)?.tag as? VideoZoom)?.reset() }
        pager.post { pager.scrollToPosition(current) }
    }

    private var firstResume = true

    override fun onResume() {
        super.onResume()
        if (resumeAt >= 0) {
            (pager.layoutManager?.findViewByPosition(current) as? FrameLayout)?.let { page ->
                (page.getChildAt(0) as? VideoView)?.let { video ->
                    // The surface is recreated and the video reopened: seek there before it is prepared
                    video.seekTo(resumeAt)
                    if (resumePlaying) video.start()
                }
            }
            resumeAt = -1
        }
        if (firstResume) {
            firstResume = false
            return
        }
        // Back from an editor: list the folder again (a saved copy appears next to the original)
        val shown = media.getOrNull(current) ?: return
        val fresh = MediaThumbnails.mediaIn(dirs)
        if (fresh.map { it.absolutePath } == media.map { it.absolutePath }) return
        media = fresh.ifEmpty { listOf(shown) }
        current = media.indexOfFirst { it.absolutePath == shown.absolutePath }.coerceAtLeast(0)
        pager.adapter?.notifyDataSetChanged()
        pager.scrollToPosition(current)
        updateTitle()
    }

    private inner class PagesAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = media.size
        override fun getItemViewType(position: Int) = if (MediaThumbnails.isVideo(media[position])) 1 else 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val page = FrameLayout(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            if (viewType == 1) {
                page.addView(VideoView(parent.context), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
                // Poster with a play button until playback starts
                val poster = FrameLayout(parent.context)
                poster.addView(ZoomImageView(parent.context).apply { onSingleTap = { toggleChrome() } },
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                poster.addView(ImageView(parent.context).apply {
                    setImageResource(R.drawable.ic_m_play)
                    imageTintList = ColorStateList.valueOf(Color.WHITE)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = getString(R.string.ml_search_open)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(0x99000000.toInt())
                        setStroke(1.dpToPx(), 0x40FFFFFF)
                    }
                    val p = 20.dpToPx()
                    setPadding(p, p, p, p)
                    isClickable = true
                    isFocusable = true
                }, FrameLayout.LayoutParams(72.dpToPx(), 72.dpToPx(), Gravity.CENTER))
                page.addView(poster, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                // Feedback of a double-tap seek ("-10 s" / "+10 s")
                page.addView(TextView(parent.context).apply {
                    setTextColor(Color.WHITE)
                    textSize = 18f
                    val p = 14.dpToPx()
                    setPadding(p, p / 2, p, p / 2)
                    background = GradientDrawable().apply {
                        cornerRadius = 24.dpToPx().toFloat()
                        setColor(0x99000000.toInt())
                    }
                    isVisible = false
                }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
                page.addView(VideoControls(parent.context, page.getChildAt(0) as VideoView, onActivity = { scheduleHide() }, onPlay = { hideChromeNow() }),
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            } else {
                page.addView(ZoomImageView(parent.context).apply { onSingleTap = { toggleChrome() } },
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            return object : RecyclerView.ViewHolder(page) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val file = media[position]
            val page = holder.itemView as FrameLayout
            if (getItemViewType(position) == 1) {
                val video = page.getChildAt(0) as VideoView
                val poster = page.getChildAt(1) as FrameLayout
                val image = poster.getChildAt(0) as ZoomImageView
                val play = poster.getChildAt(1)
                poster.isVisible = true
                image.setImageBitmap(null)
                MediaThumbnails.load(lifecycleScope, image, file, 1024)
                val controls = page.getChildAt(3) as VideoControls
                controls.hideNow()
                // The page may come from another video, which was muted: this one starts with its sound
                controls.show(muted = false, speed = 1f)
                video.setOnPreparedListener { controls.player = it }
                val zoom = VideoZoom(page, video).also { video.tag = it }
                zoom.reset()
                val seekLabel = page.getChildAt(2) as TextView
                // Tap: show / hide the controls; double tap on the right / left half: forward / back 10 s;
                // long press: pause / play; two fingers: zoom
                val gestures = GestureDetector(this@MediaViewerActivity, object : GestureDetector.SimpleOnGestureListener() {
                    override fun onDown(e: MotionEvent) = true
                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                        toggleChrome()
                        return true
                    }
                    override fun onDoubleTap(e: MotionEvent): Boolean {
                        val duration = video.duration
                        if (duration <= 0) return false
                        val forward = e.x >= page.width / 2f
                        val target = (video.currentPosition + if (forward) SEEK_STEP_MS else -SEEK_STEP_MS).coerceIn(0, duration)
                        video.seekTo(target)
                        controls.refresh()
                        flash(seekLabel, if (forward) "+10 s  \u00BB" else "\u00AB  -10 s", if (forward) Gravity.END else Gravity.START)
                        return true
                    }
                    // Long press: pause / play, without opening the controls
                    override fun onLongPress(e: MotionEvent) {
                        if (video.duration <= 0) return
                        page.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        val pausing = video.isPlaying
                        controls.togglePlay()
                        flash(seekLabel, if (pausing) "\u275A\u275A" else "\u25B6", Gravity.CENTER_HORIZONTAL)
                    }
                })
                // On the page, not the video: the black bands around it (the video keeps its proportions) count too
                page.setOnTouchListener { _, ev ->
                    zoom.onTouch(ev)
                    gestures.onTouchEvent(ev)
                    true
                }
                video.setOnCompletionListener {
                    poster.isVisible = true
                    zoom.reset()
                    controls.hideNow()
                    chromeVisible = true
                    updateChrome()
                }
                video.setOnErrorListener { _, _, _ ->
                    showToast(getString(R.string.ml_search_cannot_open))
                    poster.isVisible = true
                    controls.hideNow()
                    true
                }
                play.setOnClickListener {
                    poster.isVisible = false
                    video.setVideoPath(file.absolutePath)
                    video.start()
                    hideChromeNow()
                }
            } else {
                val image = page.getChildAt(0) as ZoomImageView
                image.setImageBitmap(null)
                image.tag = file.absolutePath
                lifecycleScope.launch {
                    val bitmap = withContext(Dispatchers.IO) { decodeForScreen(file) } ?: return@launch
                    if (image.tag == file.absolutePath) image.setImageBitmap(bitmap)
                }
            }
        }
    }

    /** Shows [text] for a moment over the video, at the side given by [horizontal] (double tap, long press). */
    private fun flash(label: TextView, text: String, horizontal: Int) {
        label.text = text
        (label.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = Gravity.CENTER_VERTICAL or horizontal
            marginStart = 32.dpToPx()
            marginEnd = 32.dpToPx()
        }
        label.requestLayout()
        label.animate().cancel()
        label.alpha = 1f
        label.isVisible = true
        label.animate().alpha(0f).setStartDelay(500).setDuration(300)
            .withEndAction { label.isVisible = false }.start()
    }

    /** Decodes the photo at up to about twice the screen size (enough for zooming), honouring EXIF rotation. */
    private fun decodeForScreen(file: File): Bitmap? = try {
        val dm = resources.displayMetrics
        val maxSide = maxOf(dm.widthPixels, dm.heightPixels) * 2
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxSide || bounds.outHeight / (sample * 2) >= maxSide) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val orientation = ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees == 0f) bitmap
        else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, android.graphics.Matrix().apply { postRotate(degrees) }, true)
    } catch (e: Throwable) {
        null
    }

    companion object {
        private const val SEEK_STEP_MS = 10_000
        private const val HIDE_DELAY_MS = 3_000L

        private const val EXTRA_PATH = "path"
        private const val EXTRA_DIRS = "dirs"

        fun formatDuration(ms: Long): String {
            val s = ms / 1000
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }

        fun open(context: Context, file: File) = context.startActivity(intent(context, file).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))


        /** Without a new task: from [ViewerEntryActivity], the viewer stays in the caller's task. */
        fun intent(context: Context, file: File): Intent =
            Intent(context, MediaViewerActivity::class.java).putExtra(EXTRA_PATH, file.absolutePath)

        /** Viewer of [file] swiping through the photos and videos of all [dirs], newest first (the Gallery). */
        fun intent(context: Context, file: File, dirs: List<File>): Intent =
            intent(context, file).putExtra(EXTRA_DIRS, dirs.map { it.absolutePath }.toTypedArray())
    }
}
