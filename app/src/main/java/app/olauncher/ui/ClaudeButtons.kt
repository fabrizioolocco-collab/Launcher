package app.olauncher.ui

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.Process
import android.view.View
import androidx.core.content.edit
import androidx.core.view.isVisible
import app.olauncher.R
import app.olauncher.helper.DetoxManager
import app.olauncher.helper.MenuEntry
import app.olauncher.helper.Skin
import app.olauncher.helper.dpToPx
import app.olauncher.helper.showMenuDialog
import app.olauncher.helper.showToast

/**
 * The capsule at the right of home's search bar: Claude's app to talk (the wave) and to write (the
 * pencil). The app has no documented way to open its voice mode, so each button uses the shortcut of
 * the app (the ones its icon offers) whose name fits, or the one picked with a long press; without
 * one it opens the app. Hidden when the app is missing, or from its menu (back from home's menu).
 */
class ClaudeButtons(
    private val context: Context,
    private val capsule: View,
    voice: View,
    write: View,
    /** Claude can't be used in the detox session that is running. */
    private val onBlocked: () -> Unit,
) {
    private enum class Mode(val key: String, val label: Int) {
        VOICE("voice", R.string.ml_claude_voice), WRITE("write", R.string.ml_claude_write)
    }

    private val prefs = context.getSharedPreferences("app.minimalauncher.claude", Context.MODE_PRIVATE)

    init {
        if (Skin.rugged(context)) {
            // Two keys of their own instead of one capsule
            capsule.background = null
            listOf(voice, write).forEach {
                it.background = Skin.panel(context, cutDp = 8, role = app.olauncher.helper.RuggedDrawable.Role.KEY)
                (it.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.marginStart = if (it === write) 8.dpToPx() else 0
            }
            // The line between them
            (capsule as? android.view.ViewGroup)?.let { box ->
                for (i in 0 until box.childCount) box.getChildAt(i).let { if (it !== voice && it !== write) it.isVisible = false }
            }
        } else if (Skin.isOn(context)) capsule.background = Skin.panel(context, cutDp = 8, radiusDp = 24)
        listOf(voice to Mode.VOICE, write to Mode.WRITE).forEach { (view, mode) ->
            view.setOnClickListener { open(mode) }
            view.setOnLongClickListener {
                showMenu(mode)
                true
            }
        }
        refresh()
    }

    val shown get() = prefs.getBoolean(KEY_SHOWN, true)

    fun setShown(on: Boolean) {
        prefs.edit { putBoolean(KEY_SHOWN, on) }
        if (on && !installed()) context.showToast(context.getString(R.string.ml_claude_missing))
        refresh()
    }

    /** The app may have been installed or removed meanwhile. */
    fun refresh() {
        capsule.isVisible = shown && installed()
    }

    private fun launchIntent() = context.packageManager.getLaunchIntentForPackage(PACKAGE)

    private fun installed() = launchIntent() != null

    private fun open(mode: Mode) {
        if (!DetoxManager.isAllowed(context, PACKAGE)) return onBlocked()
        val shortcut = chosen(mode, shortcuts())
        if (shortcut != null && start(shortcut)) return
        if (mode == Mode.VOICE && prefs.getString(mode.key, null) == null &&
            start(Intent(Intent.ACTION_VOICE_COMMAND).setPackage(PACKAGE))) return
        val app = launchIntent()
        if (app == null || !start(app)) context.showToast(context.getString(R.string.ml_claude_missing))
    }

    private fun start(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        false
    }

    private fun start(shortcut: ShortcutInfo): Boolean = try {
        context.getSystemService(LauncherApps::class.java).startShortcut(shortcut, null, null)
        true
    } catch (e: Exception) {
        false
    }

    /** What the app's icon offers on a long press. Only the default launcher may ask. */
    private fun shortcuts(): List<ShortcutInfo> = try {
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        if (!launcherApps.hasShortcutHostPermission()) emptyList()
        else launcherApps.getShortcuts(
            LauncherApps.ShortcutQuery().setPackage(PACKAGE).setQueryFlags(
                LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST
            ), Process.myUserHandle()
        ).orEmpty().filter { it.isEnabled }.distinctBy { it.id }
    } catch (e: Exception) {
        emptyList()
    }

    private fun label(s: ShortcutInfo) = (s.shortLabel ?: s.longLabel ?: s.id).toString()

    /** The shortcut picked, else the one that fits; null = the app itself. */
    private fun chosen(mode: Mode, list: List<ShortcutInfo>): ShortcutInfo? = when (val saved = prefs.getString(mode.key, null)) {
        null -> fitting(mode, list)
        APP -> null
        else -> list.firstOrNull { it.id == saved } ?: fitting(mode, list)
    }

    private fun fitting(mode: Mode, list: List<ShortcutInfo>): ShortcutInfo? {
        fun has(s: ShortcutInfo, words: List<String>) = "${s.id} ${s.shortLabel} ${s.longLabel}".lowercase().let { t -> words.any { it in t } }
        return when (mode) {
            Mode.VOICE -> list.firstOrNull { has(it, VOICE_WORDS) }
            Mode.WRITE -> list.firstOrNull { has(it, NEW_WORDS) && has(it, listOf("chat", "convers")) && !has(it, VOICE_WORDS + PRIVATE_WORDS) }
        }
    }

    private fun showMenu(mode: Mode) {
        val list = shortcuts()
        val saved = prefs.getString(mode.key, null)
        val current = chosen(mode, list)
        fun mark(on: Boolean) = if (on) "✓" else null
        val entries = mutableListOf(
            MenuEntry(context.getString(R.string.ml_claude_auto), value = mark(saved == null), icon = R.drawable.ic_m_bolt, section = context.getString(R.string.ml_claude_opens)) {
                prefs.edit { remove(mode.key) }
            },
            MenuEntry(context.getString(R.string.ml_claude_app), value = mark(saved == APP), icon = R.drawable.ic_m_app) {
                prefs.edit { putString(mode.key, APP) }
            },
        )
        list.forEach { s ->
            entries += MenuEntry(label(s), value = mark(saved != null && s.id == current?.id), icon = R.drawable.ic_m_open) {
                prefs.edit { putString(mode.key, s.id) }
            }
        }
        entries += MenuEntry(context.getString(R.string.ml_claude_hide), icon = R.drawable.ic_m_hide, section = "") {
            setShown(false)
            context.showToast(context.getString(R.string.ml_claude_hidden))
        }
        context.showMenuDialog(context.getString(mode.label), entries)
    }

    companion object {
        private const val PACKAGE = "com.anthropic.claude"
        private const val KEY_SHOWN = "shown"
        /** Picked: the app as it is, no shortcut. */
        private const val APP = ""
        private val VOICE_WORDS = listOf("voice", "voce", "vocal", "talk", "parla", "speak")
        private val NEW_WORDS = listOf("new", "nuov")
        private val PRIVATE_WORDS = listOf("incognito", "private", "privat", "temporan")
    }
}
