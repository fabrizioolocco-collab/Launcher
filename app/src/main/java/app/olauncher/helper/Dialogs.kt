package app.olauncher.helper

import android.content.Context
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.annotation.MenuRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import app.olauncher.R
import app.olauncher.data.Prefs
import app.olauncher.databinding.DialogBaseBinding

/**
 * Shows a popup menu hanging off the end edge of this view.
 * [configure] can add or tweak items before the menu is shown.
 */
fun View.showPopupMenu(
    @MenuRes menuRes: Int = 0,
    configure: (Menu) -> Unit = {},
    onItemClick: (MenuItem) -> Unit,
): PopupMenu {
    val popup = PopupMenu(context, this, Gravity.END)
    if (menuRes != 0) popup.menuInflater.inflate(menuRes, popup.menu)
    configure(popup.menu)
    popup.setOnMenuItemClickListener { item ->
        onItemClick(item)
        true
    }
    popup.show()
    return popup
}

/**
 * App dialog: shows without bringing back a hidden status bar, and blurs the
 * screen behind it on Android 12+, fading blur and dialog out together on dismiss.
 */
class OlDialog(context: Context) : AlertDialog(context) {

    private var blur: WindowBlur? = null
    private var screenBlur: View? = null

    init {
        // A look is on: the dialog in its shape (two cut corners, or a sheet of glass over the blur)
        if (Skin.isOn(context)) window?.setBackgroundDrawable(
            android.graphics.drawable.InsetDrawable(
                if (Skin.cut(context)) Skin.panel(context, context.getColorFromAttr(R.attr.cardColor), context.getColorFromAttr(R.attr.cardStrokeColor), 14, screws = true)
                else Skin.panel(context, 0xD91D1F38.toInt(), 0x38FFFFFF, radiusDp = 24),
                20.dpToPx(),
            )
        )
    }

    /** Stronger blur of what's behind (px); null = the usual one. */
    var blurRadius: Int? = null

    fun showRespectingStatusBar() {
        val window = window
        if (window == null || Prefs(context).showStatusBar) {
            show()
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            show()
            window.hideStatusBar()
            window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
        blur = window?.let { WindowBlur(it, blurRadius).apply { fadeIn() } }
        // The launcher's own screen out of focus too: works even where the system's blur is off
        if (screenBlur == null) screenBlur = ScreenBlur.add(context, blurRadius ?: 14.dpToPx())
    }

    override fun dismiss() {
        screenBlur?.let { ScreenBlur.remove(it) }
        screenBlur = null
        val blur = blur ?: return safeDismiss()
        this.blur = null
        blur.fadeOut { safeDismiss() }
    }

    /** The window may be gone already (its activity destroyed during the fade): nothing to close then. */
    private fun safeDismiss() {
        try {
            if (isShowing) super.dismiss()
        } catch (e: IllegalArgumentException) {
            e.printStackTrace()
        }
    }
}

/**
 * Builds a dialog using the app's own layout: a title row with a close icon,
 * an optional [message] or custom [content], and a text [action] at the end.
 * [content] receives the container so the inflated view keeps its XML margins.
 */
fun Context.createDialog(
    @StringRes title: Int,
    @StringRes action: Int,
    @StringRes message: Int = 0,
    @StringRes neutral: Int = 0,
    onNeutral: () -> Unit = {},
    onAction: () -> Unit = {},
    content: ((ViewGroup) -> View)? = null,
): OlDialog {
    val dialog = OlDialog(this)
    val binding = DialogBaseBinding.inflate(LayoutInflater.from(dialog.context))
    binding.tvTitle.setText(title)
    styleTitle(binding.tvTitle)
    binding.tvAction.setText(action)
    if (message != 0) {
        binding.tvMessage.setText(message)
        binding.tvMessage.isVisible = true
    }
    if (neutral != 0) {
        binding.tvNeutral.setText(neutral)
        binding.tvNeutral.isVisible = true
    }
    content?.let {
        binding.contentContainer.addView(it(binding.contentContainer))
        binding.contentContainer.isVisible = true
    }
    dialog.setView(binding.root)
    binding.ivClose.setOnClickListener { dialog.dismiss() }
    binding.tvNeutral.setOnClickListener {
        onNeutral()
        dialog.dismiss()
    }
    binding.tvAction.setOnClickListener {
        onAction()
        dialog.dismiss()
    }
    return dialog
}

/** Title with a close icon, a message and a single action. */
fun Context.showMessageDialog(
    @StringRes title: Int,
    @StringRes message: Int,
    @StringRes action: Int,
    onAction: () -> Unit,
): OlDialog {
    val dialog = createDialog(title, action, message = message, onAction = onAction)
    dialog.showRespectingStatusBar()
    return dialog
}

/**
 * Blurs the activity under a dialog (Android 12+), ramping in. Dialogs on top of each other
 * share it: the blur goes when the last one closes.
 */
object ScreenBlur {
    private val open = java.util.WeakHashMap<View, Int>()

    fun add(context: Context, radiusPx: Int): View? {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S || context.isEinkDisplay()) return null
        val activity = context.findActivity() ?: return null
        val content = activity.findViewById<View>(android.R.id.content) ?: return null
        val count = open[content] ?: 0
        open[content] = count + 1
        if (count == 0) android.animation.ValueAnimator.ofFloat(1f, radiusPx.toFloat()).apply {
            duration = 180
            addUpdateListener {
                val r = it.animatedValue as Float
                if ((open[content] ?: 0) > 0 && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) content.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP))
            }
            start()
        }
        return content
    }

    fun remove(content: View) {
        val count = (open[content] ?: 1) - 1
        if (count > 0) {
            open[content] = count
            return
        }
        open.remove(content)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) content.setRenderEffect(null)
    }

    private fun Context.findActivity(): android.app.Activity? {
        var c: Context? = this
        while (c is android.content.ContextWrapper) {
            if (c is android.app.Activity) return c
            c = c.baseContext
        }
        return null
    }
}
