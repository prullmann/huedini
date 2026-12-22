package app.lawnchair.gestures.handlers

import android.content.Context
import app.lawnchair.LawnchairLauncher

class OpenAppDrawerGestureHandler(context: Context) : GestureHandler(context) {

    override suspend fun onTrigger(launcher: LawnchairLauncher) {
        launcher.onAllAppsRequested()
    }
}
