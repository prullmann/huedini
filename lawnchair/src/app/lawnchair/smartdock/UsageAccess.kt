package app.lawnchair.smartdock

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import android.util.Log
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/** Android's own record of which apps were used. Only readable once the user allowed usage access in the settings. */
class UsageAccess(private val context: Context) {
    class Opened(val packageName: String, val activity: String?, val time: Long)

    private val stats = context.getSystemService(UsageStatsManager::class.java)

    @Suppress("DEPRECATION")
    fun isAllowed(): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return stats != null && mode == AppOpsManager.MODE_ALLOWED
    }

    /** Every time an app came to the front, oldest first. Android keeps these for a few days only. */
    fun opened(from: Long, to: Long): List<Opened> {
        val events = runCatching { stats?.queryEvents(from, to) }
            .onFailure { Log.w(TAG, "Could not read the usage events", it) }
            .getOrNull() ?: return emptyList()
        val result = ArrayList<Opened>()
        val event = UsageEvents.Event()
        val lastSeen = HashMap<String, Long>()
        var front: String? = null
        while (events.getNextEvent(event)) {
            val name = event.packageName ?: continue
            when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    // Moving around inside an app, or a short trip to a share sheet or a permission, is still one use.
                    val away = event.timeStamp - (lastSeen[name] ?: Long.MIN_VALUE / 2)
                    if (name != front && away > SHORT_TRIP) result += Opened(name, event.className, event.timeStamp)
                    front = name
                    lastSeen[name] = event.timeStamp
                }

                UsageEvents.Event.ACTIVITY_PAUSED -> lastSeen[name] = event.timeStamp
            }
        }
        return result
    }

    /**
     * How much each app was used over the last months. The root brings minutes close to a number of openings, so that
     * an evening of video doesn't outweigh an app that is needed many times a day.
     */
    fun longTerm(now: Long): Map<String, Double> {
        val all = runCatching { stats?.queryAndAggregateUsageStats(now - LONG_TERM, now) }
            .onFailure { Log.w(TAG, "Could not read the usage statistics", it) }
            .getOrNull() ?: return emptyMap()
        return all.mapValues { sqrt(it.value.totalTimeInForeground / 60_000.0) }.filterValues { it > 0 }
    }

    private companion object {
        const val TAG = "UsageAccess"
        val SHORT_TRIP = TimeUnit.SECONDS.toMillis(30)
        val LONG_TERM = TimeUnit.DAYS.toMillis(60)
    }
}
