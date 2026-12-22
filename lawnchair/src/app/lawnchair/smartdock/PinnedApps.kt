package app.lawnchair.smartdock

import android.content.Context
import com.android.launcher3.model.data.AppInfo

/** The apps that the user wants to see on home whatever the launch history says, in the order they were pinned. */
class PinnedApps(context: Context) {
    private val state = context.getSharedPreferences("smart_dock_pins", Context.MODE_PRIVATE)

    val keys: List<String> get() = state.getString(PINS, null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()

    fun isPinned(app: AppInfo) = LaunchHistory.keyOf(app) in keys

    fun toggle(app: AppInfo) {
        val key = LaunchHistory.keyOf(app)
        val now = keys
        state.edit().putString(PINS, (if (key in now) now - key else now + key).joinToString("\n")).apply()
    }

    private companion object {
        const val PINS = "pins"
    }
}
