package app.olauncher.ui

import app.olauncher.ui.recorder.QuickRecord
import app.olauncher.helper.RuggedDrawable
import app.olauncher.helper.Skin
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.isVisible
import app.olauncher.R
import app.olauncher.data.AppModel
import app.olauncher.data.PinnedApp
import app.olauncher.data.PinnedAppsRepository
import app.olauncher.data.Prefs
import app.olauncher.helper.AppNotifications
import app.olauncher.helper.DetoxManager
import app.olauncher.helper.IconChooser
import app.olauncher.helper.IconPackManager
import app.olauncher.helper.MenuEntry
import app.olauncher.helper.NotificationRepository
import app.olauncher.helper.dpToPx
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.AppRename
import app.olauncher.helper.openAppInfo
import app.olauncher.helper.showMenuDialog
import app.olauncher.helper.HomeLock.showHomeItemMenu
import app.olauncher.helper.showToast
import app.olauncher.helper.uninstallEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The dock: a card above the search bar with one app per column of the home grid, each on its own
 * tile (red when the app has notifications), lined up with the grid's cells. Hidden while empty; apps get there from their menu or the home
 * menu.
 */
class DockController(
    private val context: Context,
    private val container: FrameLayout,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
    private val onLaunch: (AppModel.App) -> Unit,
    private val pickImage: ((Uri) -> Unit) -> Unit,
    /** Called when the dock's apps change (their notifications move between dock and home). */
    private val onChanged: () -> Unit = {},
) {
    private val repo = PinnedAppsRepository(context)
    private var dock: MutableList<PinnedApp> = repo.loadDock()
    private var apps: List<AppModel.App> = emptyList()
    private val skinned = Skin.isOn(context)
    private var notifications: Map<String, AppNotifications> = emptyMap()

    fun setApps(list: List<AppModel.App>) {
        apps = list
        render()
    }

    fun setNotifications(map: Map<String, AppNotifications>) {
        if (map == notifications) return
        notifications = map
        render()
    }

    /** Keys (package|user) of the dock's apps: they show their notifications here, not on home. */
    fun appKeys(): Set<String> = dock.map { NotificationRepository.key(it.packageName, it.user) }.toSet()

    fun contains(app: AppModel.App) = dock.any { it.samePackageAndUser(PinnedApp.from(app)) }

    /** As many apps as the home grid has columns (6 by default), so the tiles line up with it. */
    private val max get() = prefs.widgetColumns

    fun isFull() = dock.size >= max

    /** Adds [app] at the end; tells why not when it's already there or the dock is full. */
    fun add(app: AppModel.App) {
        when {
            contains(app) -> context.showToast(context.getString(R.string.ml_dock_already))
            isFull() -> context.showToast(context.getString(R.string.ml_dock_full, max))
            else -> {
                dock += PinnedApp.from(app)
                save()
            }
        }
    }

    /** Picks an app to add, from all apps. */
    fun showAddDialog() {
        if (isFull()) {
            context.showToast(context.getString(R.string.ml_dock_full, max))
            return
        }
        val entries = apps.filter { !contains(it) }.sortedBy { it.appLabel.lowercase() }.map { app ->
            MenuEntry(app.appLabel) { add(app) }
        }
        context.showMenuDialog(context.getString(R.string.ml_dock_add), entries)
    }

    private fun save() {
        repo.saveDock(dock)
        render()
        onChanged()
    }

    private fun findApp(dockApp: PinnedApp): AppModel.App? {
        if (!DetoxManager.isAllowed(context, dockApp.packageName)) return null
        return apps.firstOrNull { dockApp.matches(it) }
            ?: apps.firstOrNull { it.appPackage == dockApp.packageName && it.user.toString() == dockApp.user }
    }

    private fun notificationCount(app: AppModel.App): Int =
        notifications[NotificationRepository.key(app.appPackage, app.user.toString())]?.count ?: 0

    // ---------------------------------------------------------------- rendering

    /**
     * Essential home at rest: the dock as big keys with their names, three to a row, like the keys of
     * a phone; otherwise the usual row of tiles.
     */
    var keys = false
        set(value) {
            if (field == value) return
            field = value
            render()
        }

    fun render() {
        container.removeAllViews()
        val shown = dock.mapNotNull { d -> findApp(d)?.let { d to it } }.take(max)
        // A dock with apps keeps its room even when none is shown (detox, apps not loaded yet):
        // otherwise the home grid grows and shrinks with it and its icons get moved up for good
        container.isVisible = dock.isNotEmpty()
        if (!container.isVisible) return
        if (keys) {
            renderKeys(shown)
            return
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = if (skinned) Skin.panel(context, cutDp = 12, radiusDp = 22, role = RuggedDrawable.Role.WELL) else UiKit.cardBackground(context, 20)
            // No side padding: the card is as wide as the home grid, the tiles sit in its columns
            setPadding(0, 6.dpToPx(), 0, 6.dpToPx())
            // Long press on the card itself (between the tiles): add an app
            isLongClickable = true
            setOnLongClickListener {
                showAddDialog()
                true
            }
        }
        // One slot per grid column (with the grid's gap around each tile), so they keep their size
        // however many apps there are and stay aligned with the home's icons
        for (i in 0 until max) {
            val lp = LinearLayout.LayoutParams(0, 46.dpToPx(), 1f).apply {
                marginStart = GRID_GAP_DP.dpToPx()
                marginEnd = GRID_GAP_DP.dpToPx()
            }
            val entry = shown.getOrNull(i)
            row.addView(if (entry == null) FrameLayout(context) else tile(i, entry.first, entry.second), lp)
        }
        if (shown.isEmpty()) row.visibility = View.INVISIBLE
        container.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun renderKeys(shown: List<Pair<PinnedApp, AppModel.App>>) {
        keyViews.clear()
        container.clipChildren = false
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
        }
        shown.chunked(KEY_COLUMNS).forEachIndexed { r, line ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                clipChildren = false
            }
            for (c in 0 until KEY_COLUMNS) {
                val lp = LinearLayout.LayoutParams(0, KEY_HEIGHT_DP.dpToPx(), 1f).apply {
                    marginStart = if (c == 0) 0 else (KEY_GAP_DP / 2).dpToPx()
                    marginEnd = if (c == KEY_COLUMNS - 1) 0 else (KEY_GAP_DP / 2).dpToPx()
                }
                val entry = line.getOrNull(c)
                row.addView(if (entry == null) FrameLayout(context) else key(r * KEY_COLUMNS + c, entry.first, entry.second), lp)
            }
            column.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (r > 0) topMargin = KEY_GAP_DP.dpToPx()
            })
        }
        container.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private val keyViews = ArrayList<View>()

    /** A big key: the app's icon and name, its notifications as a red tile with their number. */
    private fun key(index: Int, dockApp: PinnedApp, app: AppModel.App) = FrameLayout(context).apply {
        val count = notificationCount(app)
        val notified = count > 0
        val red = NotificationBadge.NOTIFICATION_COLOR
        background = if (skinned) Skin.panel(
            context, if (notified) TILE_RED else context.getColorFromAttr(R.attr.tileColor), if (notified) red else null, 10, 18, role = RuggedDrawable.Role.KEY,
        ) else GradientDrawable().apply {
            cornerRadius = 18.dpToPx().toFloat()
            setColor(if (notified) TILE_RED else context.getColorFromAttr(R.attr.tileColor))
            if (notified) setStroke(1.dpToPx(), red)
        }
        foreground = UiKit.ripple(context)
        contentDescription = app.appLabel
        // A tap opens, a long press shows the menu, a key moved after the long press takes another's place
        tag = dockApp
        keyViews += this
        setOnTouchListener(TileDrag(
            this, { keyViews }, { !prefs.homeLocked },
            onClick = {
                if (notificationCount(app) > 0) NotificationBadge.showNotifications(context, app) { onLaunch(app) }
                else onLaunch(app)
            },
            onMenu = { showAppMenu(index, dockApp, app) },
            onDrop = { target ->
                val from = dock.indexOfFirst { it.samePackageAndUser(dockApp) }
                val to = (target.tag as? PinnedApp)?.let { t -> dock.indexOfFirst { it.samePackageAndUser(t) } } ?: -1
                if (from >= 0 && to >= 0 && from != to) {
                    dock.add(to, dock.removeAt(from))
                    save()
                }
            },
        ))
        val textColor = if (skinned) Skin.palette(context).text else context.getColorFromAttr(R.attr.primaryColor)
        val icon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            if (skinned && Skin.palette(context).iconTint != 0)
                colorFilter = android.graphics.PorterDuffColorFilter(Skin.palette(context).text, android.graphics.PorterDuff.Mode.MULTIPLY)
        }
        val label = android.widget.TextView(context).apply {
            text = app.appLabel
            setTextColor(textColor)
            alpha = 0.85f
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
            setAllCaps(true)
            letterSpacing = 0.08f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = android.view.Gravity.CENTER
            Skin.bodyFace(context)?.let { typeface = it }
        }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setPadding(6.dpToPx(), 0, 6.dpToPx(), 0)
            addView(icon, LinearLayout.LayoutParams(KEY_ICON_DP.dpToPx(), KEY_ICON_DP.dpToPx()))
            addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 8.dpToPx()
            })
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (notified) addView(android.widget.TextView(context).apply {
            text = if (count > 99) "99+" else count.toString()
            setTextColor(red)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(Skin.bodyFace(context) ?: typeface, android.graphics.Typeface.BOLD)
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.TOP or android.view.Gravity.END).apply { topMargin = 6.dpToPx(); marginEnd = 10.dpToPx() })
        val size = KEY_ICON_DP.dpToPx()
        val iconPack = prefs.iconPack
        scope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                IconPackManager.getIcon(context, app.appPackage, app.activityClassName, app.user, iconPack, size)
            } ?: return@launch
            icon.setImageDrawable(IconPackManager.toDrawable(context, bitmap, size))
        }
    }

    private fun tile(index: Int, dockApp: PinnedApp, app: AppModel.App) = ImageView(context).apply {
        val notified = notificationCount(app) > 0
        // The recorder while a recording goes on (started with a double tap on it): a green tile
        val recording = QuickRecord.isRecorder(app) && QuickRecord.isRecording
        background = if (skinned) Skin.panel(
            context, if (recording) TILE_GREEN else if (notified) TILE_RED else context.getColorFromAttr(R.attr.tileColor),
            if (recording) QuickRecord.GREEN else if (notified) NotificationBadge.NOTIFICATION_COLOR else 0, 8, 16, role = RuggedDrawable.Role.KEY,
        ) else GradientDrawable().apply {
            cornerRadius = 16.dpToPx().toFloat()
            if (recording) {
                setColor(TILE_GREEN)
                setStroke(1.dpToPx(), QuickRecord.GREEN)
            } else if (notified) {
                setColor(TILE_RED)
                setStroke(1.dpToPx(), NotificationBadge.NOTIFICATION_COLOR)
            } else setColor(context.getColorFromAttr(R.attr.tileColor))
        }
        foreground = UiKit.ripple(context)
        scaleType = ImageView.ScaleType.CENTER
        // White line icons take the look's text colour
        if (skinned && Skin.palette(context).iconTint != 0)
            colorFilter = android.graphics.PorterDuffColorFilter(Skin.palette(context).text, android.graphics.PorterDuff.Mode.MULTIPLY)
        contentDescription = app.appLabel
        isClickable = true
        isLongClickable = true
        setOnClickListener {
            if (notificationCount(app) > 0) NotificationBadge.showNotifications(context, app) { onLaunch(app) }
            else onLaunch(app)
        }
        setOnLongClickListener {
            showAppMenu(index, dockApp, app)
            true
        }
        val size = 28.dpToPx()
        val iconPack = prefs.iconPack
        scope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                IconPackManager.getIcon(context, app.appPackage, app.activityClassName, app.user, iconPack, size)
            } ?: return@launch
            setImageDrawable(IconPackManager.toDrawable(context, bitmap, size))
        }
    }

    private fun showAppMenu(index: Int, dockApp: PinnedApp, app: AppModel.App) {
        val position = dock.indexOfFirst { it.samePackageAndUser(dockApp) }.takeIf { it >= 0 } ?: index
        val entries = mutableListOf<MenuEntry>()
        if (position > 0) entries += MenuEntry(context.getString(R.string.ml_dock_move_left)) { move(position, -1) }
        if (position < dock.lastIndex) entries += MenuEntry(context.getString(R.string.ml_dock_move_right)) { move(position, 1) }
        if (!isFull()) entries += MenuEntry(context.getString(R.string.ml_dock_add)) { showAddDialog() }
        entries += MenuEntry(context.getString(R.string.ml_dock_remove)) {
            dock.removeAll { it.samePackageAndUser(dockApp) }
            save()
        }
        entries += MenuEntry(context.getString(R.string.ml_change_icon)) {
            IconChooser.show(context, app, scope, pickImage) { render() }
        }
        AppRename.menuEntry(context, app)?.let { entries += it }
        entries += MenuEntry(context.getString(R.string.ml_app_info)) {
            openAppInfo(context, app.user, app.appPackage)
        }
        context.uninstallEntry(app.appPackage, app.user)?.let { entries += it }
        context.showHomeItemMenu(app.appLabel, entries, header = AppNotificationsView.create(context, app))
    }

    private fun move(position: Int, delta: Int) {
        val target = position + delta
        if (target !in dock.indices) return
        dock.add(target, dock.removeAt(position))
        save()
    }

    companion object {
        /** The gap [app.olauncher.ui.widgets.WidgetGridLayout] leaves around each cell's content. */
        private const val GRID_GAP_DP = 4
        private const val TILE_RED = 0xFF3A1715.toInt()
        private const val TILE_GREEN = 0xFF14532D.toInt()
        private const val KEY_COLUMNS = 3
        private const val KEY_HEIGHT_DP = 84
        private const val KEY_GAP_DP = 8
        private const val KEY_ICON_DP = 30
    }
}
