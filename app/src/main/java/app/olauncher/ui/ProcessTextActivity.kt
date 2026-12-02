package app.olauncher.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import app.olauncher.R
import app.olauncher.helper.MenuEntry
import app.olauncher.helper.OlDialog
import app.olauncher.helper.baseDialog
import app.olauncher.helper.dpToPx
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.pillButton
import app.olauncher.helper.showMenuDialog
import app.olauncher.helper.showProgressDialog
import app.olauncher.helper.showTextInputDialog
import app.olauncher.helper.showToast
import app.olauncher.ui.recorder.Claude
import app.olauncher.ui.recorder.Groq
import app.olauncher.ui.recorder.RecorderAi
import app.olauncher.ui.recorder.RecorderStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Rewrite" in the menu that Android shows over a selected text (Copy, Paste, …): the text is
 * corrected, rewritten or translated and, in a field that can be edited, put in place of the
 * selection. Claude with its key; without it the AI of the recorder (Gemini or Groq), when set.
 */
class ProcessTextActivity : AppCompatActivity() {

    private var text = ""
    private var readOnly = false

    /** The dialog on screen: when it closes without another one taking its place, this closes too. */
    private var current: OlDialog? = null
    private var job: Job? = null
    private var cancelled = false

    private class Preset(val label: Int, val instruction: Int)

    private val presets = listOf(
        Preset(R.string.ml_pt_fix, R.string.ml_pt_fix_prompt),
        Preset(R.string.ml_pt_rephrase, R.string.ml_pt_rephrase_prompt),
        Preset(R.string.ml_pt_formal, R.string.ml_pt_formal_prompt),
        Preset(R.string.ml_pt_friendly, R.string.ml_pt_friendly_prompt),
        Preset(R.string.ml_pt_shorter, R.string.ml_pt_shorter_prompt),
        Preset(R.string.ml_pt_english, R.string.ml_pt_english_prompt),
        Preset(R.string.ml_pt_italian, R.string.ml_pt_italian_prompt),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return finish()
        text = intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
        readOnly = intent?.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false) ?: false
        if (text.isBlank()) return finish()
        showPresets()
    }

    private fun track(dialog: OlDialog) {
        current = dialog
        dialog.setOnDismissListener { if (current === dialog) finish() }
    }

    private fun claudeKey() = RecorderStore.claudeKey(this)

    /** Who answers: "Claude", or the recorder's AI when there is no Claude key; null when nothing is set. */
    private fun provider(): String? = when {
        claudeKey().isNotEmpty() -> "Claude"
        RecorderAi.blocker(this) == null -> if (RecorderAi.provider(this) == RecorderAi.GEMINI) "Gemini" else "Groq"
        else -> null
    }

    private fun showPresets() {
        val entries = presets.mapIndexed { i, p ->
            MenuEntry(getString(p.label), section = if (i == 0) getString(R.string.ml_pt_section) else null) { process(getString(p.instruction)) }
        }.toMutableList()
        entries += MenuEntry(getString(R.string.ml_pt_custom)) {
            track(showTextInputDialog(getString(R.string.ml_pt_custom), "", getString(R.string.ml_pt_custom_hint), getString(R.string.ml_pt_go)) { process(it) })
        }
        val key = claudeKey()
        entries += MenuEntry(getString(R.string.ml_pt_key), section = getString(R.string.ml_rec_section_keys),
            value = if (key.isEmpty()) getString(R.string.ml_rec_key_none) else "…" + key.takeLast(4)) { askKey(null) }
        entries += MenuEntry(getString(R.string.ml_pt_key_get)) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://console.anthropic.com/settings/keys")))
            } catch (e: Exception) {
                showToast(getString(R.string.ml_rec_cannot))
            }
            finish()
        }
        track(showMenuDialog(getString(R.string.ml_pt_label), entries))
    }

    /** The Claude key, then [then] (the instruction waiting for it), or back to the list. */
    private fun askKey(then: String?) {
        track(showTextInputDialog(getString(R.string.ml_pt_key), claudeKey(), "sk-ant-…", getString(R.string.ml_save), allowBlank = true,
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) {
            RecorderStore.setClaudeKey(this, it)
            if (then != null && provider() != null) process(then) else showPresets()
        })
    }

    private fun process(instruction: String) {
        val who = provider() ?: return askKey(instruction)
        cancelled = false
        val progress = showProgressDialog(getString(R.string.ml_pt_label), getString(R.string.ml_pt_working)) {
            cancelled = true
            job?.cancel()
            finish()
        }
        current = null
        val system = getString(R.string.ml_pt_system, instruction)
        job = lifecycleScope.launch {
            var failure: String? = null
            val answer = withContext(Dispatchers.IO) {
                try {
                    val onWait: (Long) -> Unit = { s -> runOnUiThread { progress.setMessage(getString(R.string.ml_pt_waiting, s)) } }
                    if (who == "Claude") Claude.ask(claudeKey(), system, text, onWait) { cancelled }
                    else RecorderAi.ask(this@ProcessTextActivity, listOf("system" to system, "user" to text), onWait) { cancelled }
                } catch (e: Groq.GroqException) {
                    failure = e.message
                    null
                } catch (e: Exception) {
                    failure = if (e is java.io.IOException) getString(R.string.ml_rec_no_network) else e.message
                    null
                }
            }
            if (cancelled) return@launch
            progress.dismiss()
            if (answer == null) {
                showToast(failure ?: getString(R.string.ml_rec_no_network), Toast.LENGTH_LONG)
                return@launch showPresets()
            }
            showResult(who, answer)
        }
    }

    /** The answer, to put in place of the selection or to copy; "Other" goes back to the list. */
    private fun showResult(who: String, answer: String) {
        val (dialog, binding) = baseDialog(getString(R.string.ml_pt_label))
        val ctx = dialog.context
        val primary = ctx.getColorFromAttr(R.attr.primaryColor)
        val body = TextView(ctx).apply {
            text = answer
            textSize = 16f
            setTextColor(primary)
            setTextIsSelectable(true)
            setPadding(0, 12.dpToPx(), 8.dpToPx(), 12.dpToPx())
        }
        val long = answer.length > 400 || answer.count { it == '\n' } > 10
        // The container is a FrameLayout: text and buttons go one under the other in a column of their own
        val column = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        column.addView(ScrollView(ctx).apply { addView(body) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, if (long) 340.dpToPx() else ViewGroup.LayoutParams.WRAP_CONTENT))
        val buttons = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 8.dpToPx(), 8.dpToPx(), 0)
        }
        fun add(label: String, filled: Boolean, last: Boolean, onClick: () -> Unit) = buttons.addView(
            pillButton(ctx, label, filled, primary, onClick),
            LinearLayout.LayoutParams(0, 48.dpToPx(), 1f).apply { if (!last) marginEnd = 10.dpToPx() },
        )
        add(getString(R.string.ml_pt_other), filled = false, last = false) {
            current = null
            dialog.dismiss()
            showPresets()
        }
        add(getString(R.string.ml_copy), filled = readOnly, last = readOnly) {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(who, answer))
            showToast(getString(R.string.ml_pt_copied))
            dialog.dismiss()
        }
        if (!readOnly) add(getString(R.string.ml_pt_replace), filled = true, last = true) {
            setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, answer))
            dialog.dismiss()
        }
        column.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        binding.contentContainer.addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        binding.contentContainer.isVisible = true
        track(dialog)
        dialog.showRespectingStatusBar()
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
