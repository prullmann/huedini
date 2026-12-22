package app.lawnchair.smartdock

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log
import androidx.annotation.StringRes
import com.android.launcher3.R
import com.android.launcher3.model.data.AppInfo
import java.util.Locale
import kotlin.math.roundToInt

/** Kinds of apps, ordered so that neighbours make sense in one shared group. */
enum class AppKind(@StringRes val label: Int, val glyph: String) {
    CHAT(R.string.smart_dock_kind_chat, Glyphs.MESSAGE),
    SOCIAL(R.string.smart_dock_kind_social, Glyphs.PEOPLE),
    PHOTO(R.string.smart_dock_kind_photo, Glyphs.IMAGE),
    VIDEO(R.string.smart_dock_kind_video, Glyphs.PLAY),
    MUSIC(R.string.smart_dock_kind_music, Glyphs.MUSIC),
    GAMES(R.string.smart_dock_kind_games, Glyphs.GAMEPAD),
    READ(R.string.smart_dock_kind_read, Glyphs.NEWSPAPER),
    LEARN(R.string.smart_dock_kind_learn, Glyphs.SCHOOL),
    HEALTH(R.string.smart_dock_kind_health, Glyphs.HEART),
    FOOD(R.string.smart_dock_kind_food, Glyphs.FOOD),
    SHOP(R.string.smart_dock_kind_shop, Glyphs.CART),
    MONEY(R.string.smart_dock_kind_money, Glyphs.CASH),
    HOME(R.string.smart_dock_kind_home, Glyphs.HOUSE),
    TRAVEL(R.string.smart_dock_kind_travel, Glyphs.AIRPLANE),
    TRANSIT(R.string.smart_dock_kind_transit, Glyphs.TRAIN),
    WEATHER(R.string.smart_dock_kind_weather, Glyphs.CLOUD),
    WORK(R.string.smart_dock_kind_work, Glyphs.BRIEFCASE),
    FILES(R.string.smart_dock_kind_files, Glyphs.FOLDER),
    INTERNET(R.string.smart_dock_kind_internet, Glyphs.WEB),
    PHONE(R.string.smart_dock_kind_phone, Glyphs.CELLPHONE),
    TOOLS(R.string.smart_dock_kind_tools, Glyphs.WRENCH),
    OTHER(R.string.smart_dock_kind_other, Glyphs.DOTS),
}

/**
 * Sorts apps into kinds, then joins neighbouring kinds into groups of about the same size.
 *
 * A kind is never split, so no two groups have the same name. A big group scrolls instead.
 */
object AppCategories {
    private const val TAG = "AppCategories"
    private const val IDEAL_SIZE = 9
    private const val MAX_GROUPS = 10

    /** Store categories that say enough about an app. */
    private val clearCategories = mapOf(
        "Art & Design" to AppKind.PHOTO,
        "Auto & Vehicles" to AppKind.TRANSIT,
        "Beauty" to AppKind.SHOP,
        "Books & Reference" to AppKind.READ,
        "Comics" to AppKind.READ,
        "Dating" to AppKind.SOCIAL,
        "Education" to AppKind.LEARN,
        "Events" to AppKind.SOCIAL,
        "Finance" to AppKind.MONEY,
        "Food & Drink" to AppKind.FOOD,
        "Game" to AppKind.GAMES,
        "Health & Fitness" to AppKind.HEALTH,
        "House & Home" to AppKind.HOME,
        "Maps & Navigation" to AppKind.TRANSIT,
        "Medical" to AppKind.HEALTH,
        "Music & Audio" to AppKind.MUSIC,
        "News & Magazines" to AppKind.READ,
        "Parenting" to AppKind.HOME,
        "Personalization" to AppKind.PHONE,
        "Photography" to AppKind.PHOTO,
        "Shopping" to AppKind.SHOP,
        "Social" to AppKind.SOCIAL,
        "Sports" to AppKind.HEALTH,
        "Travel & Local" to AppKind.TRAVEL,
        "Video Players & Editors" to AppKind.VIDEO,
        "Weather" to AppKind.WEATHER,
    )

    /** Store categories that hold a bit of everything. The name of the app counts more. */
    private val vagueCategories = mapOf(
        "Business" to AppKind.WORK,
        "Communication" to AppKind.CHAT,
        "Entertainment" to AppKind.VIDEO,
        "Libraries & Demo" to AppKind.TOOLS,
        "Lifestyle" to AppKind.HOME,
        "Productivity" to AppKind.WORK,
        "Tools" to AppKind.TOOLS,
    )

    fun group(context: Context, apps: List<AppInfo>): List<DockSection> {
        val kinds = kindsOf(context, apps)
        val byKind = apps.groupBy { kinds[it] ?: AppKind.OTHER }
        val present = AppKind.entries.filter { it in byKind }
        return balance(present.map { byKind.getValue(it).size }).map { range ->
            val members = present.slice(range)
            val main = members.sortedByDescending { byKind.getValue(it).size }.take(2)
            DockSection(
                label = nameOf(context, main.sortedBy { it.ordinal }),
                glyph = main[0].glyph,
                apps = members.flatMap { byKind.getValue(it) }.sortedBy { it.sortTitle },
            )
        }
    }

    private fun nameOf(context: Context, kinds: List<AppKind>): String {
        val names = kinds.map { context.getString(it.label) }
        if (names.size < 2) return names[0]
        return "${names[0]} & ${if (Locale.getDefault().language == "en") names[1].lowercase() else names[1]}"
    }

    /** Joins neighbours so that the groups are even and few kinds go unnamed. Returns the range of each group. */
    fun balance(sizes: List<Int>): List<IntRange> {
        val n = sizes.size
        if (n == 0) return emptyList()
        val total = sizes.sum()
        val groups = (total / IDEAL_SIZE.toFloat()).roundToInt().coerceIn(1, minOf(MAX_GROUPS, n))
        val target = total / groups.toDouble()
        val best = Array(groups + 1) { DoubleArray(n + 1) { Double.MAX_VALUE } }
        val from = Array(groups + 1) { IntArray(n + 1) }
        best[0][0] = 0.0
        for (g in 1..groups) {
            for (end in g..n) {
                for (start in g - 1 until end) {
                    if (best[g - 1][start] == Double.MAX_VALUE) continue
                    val part = sizes.subList(start, end)
                    val off = (part.sum() - target) / target
                    // A name has room for two kinds.
                    val unnamed = part.sortedDescending().drop(2).sum() / target
                    val cost = best[g - 1][start] + off * off + 2 * unnamed
                    if (cost < best[g][end]) {
                        best[g][end] = cost
                        from[g][end] = start
                    }
                }
            }
        }
        val ranges = ArrayDeque<IntRange>()
        var end = n
        for (g in groups downTo 1) {
            ranges.addFirst(from[g][end] until end)
            end = from[g][end]
        }
        return ranges
    }

    private fun kindsOf(context: Context, apps: List<AppInfo>): Map<AppInfo, AppKind> {
        val store = try {
            StoreCategories.load(context)
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the store categories", e)
            null
        }
        val words = AppWords.load(context)
        val pm = context.packageManager
        return apps.associateWith { app ->
            val name = app.targetPackage ?: return@associateWith AppKind.OTHER
            kindOf(app.sortTitle, name, store?.of(name), words) { declaredKind(pm, name) }
        }
    }

    fun kindOf(title: String, packageName: String, category: String?, words: AppWords, declared: () -> AppKind?): AppKind = words.ofPackage(packageName)
        ?: clearCategories[category]
        ?: declared()?.takeIf { it != AppKind.WORK }
        ?: words.ofName(title, packageName)
        ?: vagueCategories[category]
        ?: declared()
        ?: AppKind.OTHER

    /** What the app says about itself. Few do. */
    private fun declaredKind(pm: PackageManager, packageName: String): AppKind? {
        val category = runCatching { pm.getApplicationInfo(packageName, 0).category }.getOrNull()
        return when (category) {
            ApplicationInfo.CATEGORY_GAME -> AppKind.GAMES
            ApplicationInfo.CATEGORY_AUDIO -> AppKind.MUSIC
            ApplicationInfo.CATEGORY_VIDEO -> AppKind.VIDEO
            ApplicationInfo.CATEGORY_IMAGE -> AppKind.PHOTO
            ApplicationInfo.CATEGORY_SOCIAL -> AppKind.SOCIAL
            ApplicationInfo.CATEGORY_NEWS -> AppKind.READ
            ApplicationInfo.CATEGORY_MAPS -> AppKind.TRANSIT
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> AppKind.WORK
            else -> null
        }
    }
}
