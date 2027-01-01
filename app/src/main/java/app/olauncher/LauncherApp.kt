package app.olauncher

import android.app.Application
import app.olauncher.helper.Skin

class LauncherApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // The look chosen in the settings colours every screen of the launcher
        Skin.register(this)
        // What counts as a touch, and the tick it gives, in every screen
        app.olauncher.helper.TouchGuard.register(this)
        // The Garmin watch app, when there is one, asks here for the day's events and todos
        app.olauncher.helper.GarminBridge.start(this)
        // The todos shared with Claude, when a server is set in the ToDo app
        app.olauncher.helper.TodoSync.start(this)
    }
}
