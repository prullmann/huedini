package app.lawnchair.smartdock

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import androidx.annotation.StringRes
import app.lawnchair.flowerpot.Flowerpot
import com.android.launcher3.R
import com.android.launcher3.model.data.AppInfo
import java.util.Locale
import kotlin.math.roundToInt

/** Kinds of apps, ordered so that neighbours make sense in one shared group. */
enum class AppKind(@StringRes val label: Int, val glyph: String) {
    CHAT(R.string.smart_dock_kind_chat, Glyphs.MESSAGE),
    SOCIAL(R.string.smart_dock_kind_social, Glyphs.PEOPLE),
    PHOTO(R.string.smart_dock_kind_photo, Glyphs.PLAY),
    VIDEO(R.string.smart_dock_kind_video, Glyphs.PLAY),
    MUSIC(R.string.smart_dock_kind_music, Glyphs.MUSIC),
    GAMES(R.string.smart_dock_kind_games, Glyphs.SHAPES),
    READ(R.string.smart_dock_kind_read, Glyphs.SCHOOL),
    LEARN(R.string.smart_dock_kind_learn, Glyphs.SCHOOL),
    HEALTH(R.string.smart_dock_kind_health, Glyphs.SCHOOL),
    TRAVEL(R.string.smart_dock_kind_travel, Glyphs.MAP),
    FOOD(R.string.smart_dock_kind_food, Glyphs.CART),
    SHOP(R.string.smart_dock_kind_shop, Glyphs.CART),
    MONEY(R.string.smart_dock_kind_money, Glyphs.CASH),
    HOME(R.string.smart_dock_kind_home, Glyphs.CASH),
    TOOLS(R.string.smart_dock_kind_tools, Glyphs.WRENCH),
    WORK(R.string.smart_dock_kind_work, Glyphs.BRIEFCASE),
}

/** Sorts apps into kinds, then cuts the row of kinds into groups of about the same size. */
object AppCategories {
    private const val TAG = "AppCategories"
    private const val IDEAL_SIZE = 9
    private const val MAX_GROUPS = 10

    /** The specific store categories come first: many apps are also listed under a vague one. */
    private val potKinds = linkedMapOf(
        "WEATHER" to AppKind.TRAVEL,
        "DATING" to AppKind.SOCIAL,
        "COMICS" to AppKind.READ,
        "SPORTS" to AppKind.HEALTH,
        "MEDICAL" to AppKind.HEALTH,
        "HEALTH_AND_FITNESS" to AppKind.HEALTH,
        "FINANCE" to AppKind.MONEY,
        "FOOD_AND_DRINK" to AppKind.FOOD,
        "GAME" to AppKind.GAMES,
        "MAPS_AND_NAVIGATION" to AppKind.TRAVEL,
        "AUTO_AND_VEHICLES" to AppKind.TRAVEL,
        "HOUSE_AND_HOME" to AppKind.HOME,
        "PARENTING" to AppKind.HOME,
        "BEAUTY" to AppKind.SHOP,
        "SHOPPING" to AppKind.SHOP,
        "MUSIC" to AppKind.MUSIC,
        "SOCIAL" to AppKind.SOCIAL,
        "COMMUNICATION" to AppKind.CHAT,
        "PHOTOGRAPHY" to AppKind.PHOTO,
        "ART_AND_DESIGN" to AppKind.PHOTO,
        "NEWS" to AppKind.READ,
        "BOOKS_AND_REFERENCE" to AppKind.READ,
        "EDUCATION" to AppKind.LEARN,
        "VIDEO" to AppKind.VIDEO,
        "BUSINESS" to AppKind.WORK,
        "PRODUCTIVITY" to AppKind.WORK,
        "ENTERTAINMENT" to AppKind.VIDEO,
        "EVENTS" to AppKind.SOCIAL,
        "LIFESTYLE" to AppKind.HOME,
        "PERSONALIZATION" to AppKind.TOOLS,
        "LIBRARIES_AND_DEMO" to AppKind.TOOLS,
        "TOOLS" to AppKind.TOOLS,
    )

    fun group(context: Context, apps: List<AppInfo>): List<DockSection> {
        val kinds = kindsOf(context, apps)
        val byKind = apps.groupBy { kinds[it.targetPackage] ?: AppKind.TOOLS }
        val row = AppKind.entries.flatMap { kind -> byKind[kind].orEmpty().map { kind to it } }
        val cuts = balance(row.map { it.first.ordinal })
        val groups = cuts.zipWithNext { from, to -> row.subList(from, to) }
        val totals = byKind.mapValues { it.value.size }
        val names = groups.map { nameOf(context, it) }
        return groups.mapIndexed { i, members ->
            val main = members.groupingBy { it.first }.eachCount().maxBy { it.value }.key
            val single = members.all { it.first == main }
            val repeated = names.count { it == names[i] } > 1
            val range = if (repeated || (single && totals.getValue(main) > members.size)) letterRange(members.map { it.second }) else ""
            DockSection(
                label = names[i] + range,
                glyph = main.glyph,
                apps = members.map { it.second }.sortedBy { it.sortTitle },
            )
        }
    }

    private fun letterRange(apps: List<AppInfo>): String {
        val initials = apps.mapNotNull { it.sortTitle.firstOrNull()?.uppercaseChar() }
        return if (initials.isEmpty()) "" else " ${initials.min()}–${initials.max()}"
    }

    private fun nameOf(context: Context, members: List<Pair<AppKind, AppInfo>>): String {
        val counts = members.groupingBy { it.first }.eachCount()
        val main = counts.entries.sortedByDescending { it.value }.take(2)
            .filter { it.value > 1 || counts.size <= 2 }
            .map { it.key }.sortedBy { it.ordinal }.ifEmpty { counts.keys.take(2) }
        val first = context.getString(main[0].label)
        if (main.size < 2) return first
        var second = context.getString(main[1].label)
        if (Locale.getDefault().language == "en") second = second.lowercase()
        return "$first & $second"
    }

    /**
     * Finds the cuts that keep groups even, while avoiding to split a kind or to mix many of them.
     * Returns group boundaries, including 0 and the size.
     */
    fun balance(kinds: List<Int>): List<Int> {
        val n = kinds.size
        if (n == 0) return emptyList()
        val groups = (n / IDEAL_SIZE.toFloat()).roundToInt().coerceIn(1, MAX_GROUPS)
        val target = n / groups.toDouble()
        val best = Array(groups + 1) { DoubleArray(n + 1) { Double.MAX_VALUE } }
        val from = Array(groups + 1) { IntArray(n + 1) }
        best[0][0] = 0.0
        for (g in 1..groups) {
            for (end in g..n) {
                var mixed = 1
                for (start in end - 1 downTo g - 1) {
                    if (start < end - 1 && kinds[start] != kinds[start + 1]) mixed++
                    if (best[g - 1][start] == Double.MAX_VALUE) continue
                    val off = (end - start - target) / target
                    val split = if (start > 0 && kinds[start - 1] == kinds[start]) 0.25 else 0.0
                    val cost = best[g - 1][start] + off * off * 4 + split + 0.3 * maxOf(0, mixed - 2)
                    if (cost < best[g][end]) {
                        best[g][end] = cost
                        from[g][end] = start
                    }
                }
            }
        }
        val cuts = ArrayDeque(listOf(n))
        for (g in groups downTo 1) cuts.addFirst(from[g][cuts.first()])
        return cuts
    }

    private fun kindsOf(context: Context, apps: List<AppInfo>): Map<String, AppKind> {
        val result = HashMap<String, AppKind>()
        val manager = Flowerpot.Manager.getInstance(context)
        potKinds.forEach { (pot, kind) ->
            val open = apps.filter { it.targetPackage !in result }
            try {
                manager.getPot(pot)?.categorizeApps(open)?.values?.flatten()?.forEach { app ->
                    app.targetPackage?.let { result.putIfAbsent(it, kind) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not apply the $pot rules", e)
            }
        }
        apps.mapNotNull { it.targetPackage }.filter { it !in result }.forEach { name ->
            systemKind(context, name)?.let { result[name] = it }
        }
        return result
    }

    private fun systemKind(context: Context, packageName: String): AppKind? {
        val category = runCatching { context.packageManager.getApplicationInfo(packageName, 0).category }.getOrNull()
        return when (category) {
            ApplicationInfo.CATEGORY_GAME -> AppKind.GAMES
            ApplicationInfo.CATEGORY_AUDIO -> AppKind.MUSIC
            ApplicationInfo.CATEGORY_VIDEO -> AppKind.VIDEO
            ApplicationInfo.CATEGORY_IMAGE -> AppKind.PHOTO
            ApplicationInfo.CATEGORY_SOCIAL -> AppKind.SOCIAL
            ApplicationInfo.CATEGORY_NEWS -> AppKind.READ
            ApplicationInfo.CATEGORY_MAPS -> AppKind.TRAVEL
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> AppKind.WORK
            else -> null
        }
    }
}
