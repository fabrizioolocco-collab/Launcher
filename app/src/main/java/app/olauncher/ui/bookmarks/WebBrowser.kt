package app.olauncher.ui.bookmarks

import android.content.Context

/** Chrome: the browser the bookmarks and the web search of home open in; without it, the phone's default one. */
object WebBrowser {
    const val PACKAGE = "com.android.chrome"

    /** Chrome's package when it is installed and not turned off, or null. */
    fun installed(context: Context): String? = try {
        PACKAGE.takeIf { context.packageManager.getApplicationInfo(it, 0).enabled }
    } catch (e: Exception) {
        null
    }
}
