package app.olauncher.ui

import android.app.Activity
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.olauncher.R
import app.olauncher.helper.Motion
import app.olauncher.helper.dpToPx
import app.olauncher.helper.getColorFromAttr

/** A bar at the bottom for a few seconds after something was removed without asking: one tap brings it back. */
object UndoBar {
    private const val TAG = "undo_bar"
    private const val SHOWN_MS = 5000L

    fun show(activity: Activity, text: String, onUndo: () -> Unit) {
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        root.findViewWithTag<View>(TAG)?.let { root.removeView(it) }
        val bar = LinearLayout(activity).apply {
            tag = TAG
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.cardBackground(activity, 16)
            elevation = 6.dpToPx().toFloat()
            setPadding(16.dpToPx(), 2.dpToPx(), 6.dpToPx(), 2.dpToPx())
            isClickable = true
        }
        bar.addView(TextView(activity).apply {
            this.text = text
            textSize = 15f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(activity.getColorFromAttr(R.attr.primaryColor))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(TextView(activity).apply {
            setText(R.string.ml_todo_undo)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(UiKit.accent(activity))
            setPadding(14.dpToPx(), 13.dpToPx(), 14.dpToPx(), 13.dpToPx())
            setOnClickListener {
                root.removeView(bar)
                onUndo()
            }
        })
        root.addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(16.dpToPx(), 0, 16.dpToPx(), 56.dpToPx())
        })
        bar.alpha = 0f
        bar.translationY = 20.dpToPx().toFloat()
        bar.animate().alpha(1f).translationY(0f).setInterpolator(Motion.spring).setDuration(Motion.SPRING_MS).start()
        bar.postDelayed({ if (bar.parent != null) root.removeView(bar) }, SHOWN_MS)
    }
}
