package app.lawnchair.smartdock

import android.content.Context
import com.android.launcher3.model.data.AppInfo
import java.text.Collator
import java.text.Normalizer

/** One letter, color or category with its apps, most used first. */
class DockSection(
    val label: String,
    val apps: List<AppInfo>,
    val swatch: Int? = null,
    val secondSwatch: Int? = null,
    val glyph: String? = null,
) {
    /** The same section with the most used apps first. The others keep their order. */
    fun ranked(usage: Map<String, Double>) = DockSection(label, apps.sortedByDescending { usage[LaunchHistory.keyOf(it)] ?: 0.0 }, swatch, secondSwatch, glyph)

    /** The label, wrapped to fit a category tile. */
    val lines: List<String> = label.split(" & ").let { if (it.size == 2) listOf("${it[0]} &", it[1]) else it }
}

/** Everything the dock can show for the installed apps. Built off the main thread. */
class SmartDockIndex(
    val apps: List<AppInfo>,
    val letters: List<DockSection>,
    val colors: List<DockSection>,
    val categories: List<DockSection>,
    val likely: List<LikelyApp>,
) {
    /** Looks at the launch history again: which apps are likely now, and which are used most. */
    fun ranked(context: Context, history: LaunchHistory): SmartDockIndex {
        history.update(context, apps)
        val usage = history.usage()
        return SmartDockIndex(
            apps = apps,
            letters = letters.map { it.ranked(usage) },
            colors = colors.map { it.ranked(usage) },
            categories = categories.map { it.ranked(usage) },
            likely = history.likelyApps(context, apps),
        )
    }

    companion object {
        val EMPTY = SmartDockIndex(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())

        fun build(context: Context, apps: List<AppInfo>, history: LaunchHistory): SmartDockIndex {
            val sorted = apps.sortedWith(compareBy(Collator.getInstance()) { it.sortTitle })
            return SmartDockIndex(
                apps = sorted,
                letters = letters(sorted),
                colors = colors(context, sorted),
                categories = AppCategories.group(context, sorted),
                likely = emptyList(),
            ).ranked(context, history)
        }

        private fun letters(apps: List<AppInfo>): List<DockSection> {
            val firstWord = sortedMapOf<Char, MutableList<AppInfo>>()
            val laterWord = HashMap<Char, MutableList<AppInfo>>()
            for (app in apps) {
                val initials = initials(app.sortTitle)
                initials.forEachIndexed { i, initial ->
                    val list = firstWord.getOrPut(initial) { mutableListOf() }
                    if (i == 0) list += app else laterWord.getOrPut(initial) { mutableListOf() } += app
                }
            }
            return firstWord.map { (initial, first) -> DockSection(initial.toString(), first + laterWord[initial].orEmpty()) }
        }

        /** The distinct first characters of every word. Digits share one stop. */
        fun initials(title: String): List<Char> = Normalizer.normalize(title, Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .mapNotNull { it.firstOrNull() }
            .map { if (it.isDigit()) '#' else it.uppercaseChar() }
            .distinct()

        private fun colors(context: Context, apps: List<AppInfo>): List<DockSection> {
            val main = HashMap<HueBucket, MutableList<AppInfo>>()
            val second = HashMap<HueBucket, MutableList<AppInfo>>()
            for (app in apps) {
                IconColors.classify(app.bitmap.icon).forEachIndexed { i, bucket ->
                    (if (i == 0) main else second).getOrPut(bucket) { mutableListOf() } += app
                }
            }
            return HueBucket.entries.mapNotNull { bucket ->
                val members = main[bucket].orEmpty() + second[bucket].orEmpty()
                if (members.isEmpty()) null else DockSection(context.getString(bucket.label), members, bucket.swatch, bucket.secondSwatch)
            }
        }
    }
}

val AppInfo.sortTitle: String get() = title?.toString()?.trim().orEmpty()
