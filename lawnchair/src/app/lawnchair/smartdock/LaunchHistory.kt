package app.lawnchair.smartdock

import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import android.util.Log
import com.android.launcher3.model.data.AppInfo
import java.io.File
import java.util.Calendar
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow

class LikelyApp(val app: AppInfo, val isNew: Boolean)

/** Remembers when apps were opened, on this device only, to guess which ones come next. */
class LaunchHistory(context: Context) {
    private class Launch(val key: String, val time: Long)

    private val file = File(context.filesDir, "smart_dock_launches")
    private val launches = ArrayList<Launch>()
    private var loaded = false

    @Synchronized
    fun record(app: AppInfo) {
        load()
        val launch = Launch(keyOf(app), System.currentTimeMillis())
        launches += launch
        try {
            if (launches.size > MAX_ENTRIES + 500) {
                launches.subList(0, launches.size - MAX_ENTRIES).clear()
                file.writeText(launches.joinToString("") { "${it.time} ${it.key}\n" })
            } else {
                file.appendText("${launch.time} ${launch.key}\n")
            }
        } catch (e: java.io.IOException) {
            Log.w(TAG, "Could not save the launch history", e)
        }
    }

    @Synchronized
    fun likelyApps(context: Context, apps: List<AppInfo>, now: Long = System.currentTimeMillis()): List<LikelyApp> {
        load()
        val scores = scores(now)
        val fresh = newApps(context, apps, now, scores.keys)
        val used = apps.filter { keyOf(it) in scores }.sortedByDescending { scores.getValue(keyOf(it)) }
        // New apps keep a fixed place in the first two rows, without pushing out the clear favorites.
        val head = used.take(NEW_APPS_AT) + fresh.take(MAX_NEW) + used.drop(NEW_APPS_AT)
        return (head + usualApps(context, apps) + apps)
            .distinctBy { keyOf(it) }
            .take(MAX_LIKELY)
            .map { app -> LikelyApp(app, app in fresh) }
    }

    /** How much each app is used, whatever the time of day. It changes slowly, so apps stay where people look for them. */
    @Synchronized
    fun usage(now: Long = System.currentTimeMillis()): Map<String, Double> {
        load()
        val result = HashMap<String, Double>()
        for (launch in launches) {
            val ageDays = (now - launch.time).coerceAtLeast(0) / DAY.toDouble()
            result.merge(launch.key, 0.5.pow(ageDays / 30), Double::plus)
        }
        return result
    }

    /** Every launch counts, more so when recent, around this time of day, or on this weekday. */
    private fun scores(now: Long): Map<String, Double> {
        val calendar = Calendar.getInstance().apply { timeInMillis = now }
        val minute = calendar.minuteOfDay
        val day = calendar.get(Calendar.DAY_OF_WEEK)
        val result = HashMap<String, Double>()
        for (launch in launches) {
            calendar.timeInMillis = launch.time
            val ageDays = (now - launch.time).coerceAtLeast(0) / DAY.toDouble()
            val apart = abs(calendar.minuteOfDay - minute).let { min(it, 24 * 60 - it) }
            val sameTime = exp(-(apart / 75.0).pow(2))
            val sameDay = if (calendar.get(Calendar.DAY_OF_WEEK) == day) 1.0 else 0.0
            val weight = 0.5.pow(ageDays / 14) * (1 + 3 * sameTime + 2 * sameTime * sameDay)
            result.merge(launch.key, weight, Double::plus)
        }
        return result
    }

    private fun newApps(context: Context, apps: List<AppInfo>, now: Long, used: Set<String>): List<AppInfo> {
        val pm = context.packageManager
        // Apps restored during phone setup are not news, so ignore anything older than this launcher.
        val since = maxOf(now - NEW_FOR, installTime(pm, context.packageName))
        return apps.map { it to installTime(pm, it.targetPackage) }
            .filter { (app, time) -> time > since && keyOf(app) !in used && app.targetPackage != context.packageName }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    private fun installTime(pm: android.content.pm.PackageManager, packageName: String?) = packageName?.let { runCatching { pm.getPackageInfo(it, 0).firstInstallTime }.getOrNull() } ?: 0L

    /** What most people open most, for the first days without a history. */
    private fun usualApps(context: Context, apps: List<AppInfo>): List<AppInfo> {
        fun app(category: String) = Intent(Intent.ACTION_MAIN).addCategory(category)
        val pm = context.packageManager
        return listOf(
            Intent(Intent.ACTION_DIAL),
            app(Intent.CATEGORY_APP_MESSAGING),
            app(Intent.CATEGORY_APP_BROWSER),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
            app(Intent.CATEGORY_APP_EMAIL),
            app(Intent.CATEGORY_APP_GALLERY),
            app(Intent.CATEGORY_APP_CALENDAR),
            app(Intent.CATEGORY_APP_MAPS),
            app(Intent.CATEGORY_APP_MUSIC),
            app(Intent.CATEGORY_APP_CONTACTS),
            app(Intent.CATEGORY_APP_MARKET),
            Intent(android.provider.Settings.ACTION_SETTINGS),
        ).mapNotNull { intent ->
            val name = runCatching { pm.resolveActivity(intent, 0)?.activityInfo?.packageName }.getOrNull()
            apps.firstOrNull { it.targetPackage == name }
        }
    }

    private fun load() {
        if (loaded) return
        loaded = true
        if (!file.exists()) return
        try {
            file.forEachLine { line ->
                val time = line.substringBefore(' ').toLongOrNull() ?: return@forEachLine
                launches += Launch(line.substringAfter(' '), time)
            }
        } catch (e: java.io.IOException) {
            Log.w(TAG, "Could not read the launch history", e)
        }
    }

    private val Calendar.minuteOfDay get() = get(Calendar.HOUR_OF_DAY) * 60 + get(Calendar.MINUTE)

    companion object {
        private const val TAG = "LaunchHistory"
        private const val MAX_ENTRIES = 4000
        private const val MAX_LIKELY = 40
        private const val MAX_NEW = 3
        private const val NEW_APPS_AT = 7
        private val DAY = TimeUnit.DAYS.toMillis(1)
        private val NEW_FOR = TimeUnit.DAYS.toMillis(4)

        fun keyOf(app: AppInfo): String = "${app.componentName?.flattenToShortString()}#${app.user.hashCode()}"
    }
}
