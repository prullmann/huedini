package app.lawnchair.smartdock

import android.graphics.Bitmap
import android.graphics.Color
import androidx.annotation.StringRes
import androidx.core.graphics.scale
import com.android.launcher3.R

/**
 * A stop on the color slider. The order here is the order on screen.
 *
 * The steps are far enough apart to know at once under which one to look. There is no white: it is the background of
 * nearly half of all icons, so those are found by the color of their logo.
 */
enum class HueBucket(@StringRes val label: Int, val swatch: Int?, val secondSwatch: Int? = null) {
    RED(R.string.smart_dock_color_red, 0xFFE5322D.toInt()),
    ORANGE(R.string.smart_dock_color_orange, 0xFFFB7A1E.toInt()),
    YELLOW(R.string.smart_dock_color_yellow, 0xFFFFCB1F.toInt()),
    GREEN(R.string.smart_dock_color_green, 0xFF43B649.toInt()),
    TEAL(R.string.smart_dock_color_teal, 0xFF12A594.toInt()),
    BLUE(R.string.smart_dock_color_blue, 0xFF2374E8.toInt()),
    PURPLE_PINK(R.string.smart_dock_color_purple_pink, 0xFF7C4DF0.toInt(), 0xFFF062A4.toInt()),
    BLACK(R.string.smart_dock_color_black, 0xFF1B1C20.toInt()),
    GREY(R.string.smart_dock_color_grey, 0xFF8A8F98.toInt()),
    MULTI(R.string.smart_dock_color_multi, null),
}

object IconColors {
    private const val SIZE = 40

    /** Shades that people see as one color when deciding whether an icon is colorful. */
    private val families = listOf(
        listOf(HueBucket.RED),
        listOf(HueBucket.ORANGE, HueBucket.YELLOW),
        listOf(HueBucket.GREEN, HueBucket.TEAL),
        listOf(HueBucket.BLUE),
        listOf(HueBucket.PURPLE_PINK),
    )
    private val hues = families.flatten()

    /** The sections an icon belongs to, best match first. */
    fun classify(icon: Bitmap): List<HueBucket> {
        val readable = if (icon.config == Bitmap.Config.HARDWARE) {
            icon.copy(Bitmap.Config.ARGB_8888, false) ?: return listOf(HueBucket.GREY)
        } else {
            icon
        }
        val small = readable.scale(SIZE, SIZE)
        val pixels = IntArray(SIZE * SIZE)
        small.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        return classify(pixels)
    }

    fun classify(pixels: IntArray): List<HueBucket> {
        val counts = IntArray(HueBucket.entries.size)
        val hsv = FloatArray(3)
        var opaque = 0
        // Light red is pink, unless it is only the soft edge of something red.
        var lightRed = 0
        var white = 0
        // Between green, teal and blue, people disagree. The average hue there tells how close the call is.
        var coolHue = 0f
        var cool = 0
        // How many black and grey pixels there are of each brightness.
        val shades = IntArray(10)
        for (pixel in pixels) {
            if (Color.alpha(pixel) < 160) continue
            opaque++
            Color.colorToHSV(pixel, hsv)
            val bucket = bucketOf(hsv[0], hsv[1], hsv[2])
            if (bucket == null) {
                white++
                continue
            }
            if (bucket == HueBucket.BLACK || bucket == HueBucket.GREY) shades[(hsv[2] * 10).toInt().coerceAtMost(9)]++
            if (bucket == HueBucket.RED && hsv[2] > 0.85f && hsv[1] < 0.72f) lightRed++ else counts[bucket.ordinal]++
            if (bucket == HueBucket.GREEN || bucket == HueBucket.TEAL || bucket == HueBucket.BLUE) {
                coolHue += hsv[0]
                cool++
            }
        }
        val lightRedBucket = if (counts[HueBucket.RED.ordinal] > 0.4f * lightRed) HueBucket.RED else HueBucket.PURPLE_PINK
        counts[lightRedBucket.ordinal] += lightRed

        // White is only the background here, so everything is measured against the rest.
        val rest = (opaque - white).toFloat()
        if (opaque == 0 || rest / opaque < 0.02f) return listOf(HueBucket.GREY)
        fun share(bucket: HueBucket) = counts[bucket.ordinal] / rest

        val colored = hues.sumOf { counts[it.ordinal] } / rest
        if (colored * rest / opaque > 0.08f) {
            val familyShares = families.map { family -> family.sumOf { counts[it.ordinal] } / rest / colored }
            val most = familyShares.max()
            val multi = (familyShares.count { it > 0.1f } >= 3 && most < 0.62f) || (familyShares.count { it > 0.06f } >= 4 && most < 0.75f)
            if (multi) return listOf(HueBucket.MULTI)
        }

        val (hue, secondHue) = hues.sortedByDescending(::share)
        // The soft edges of a black logo on white are grey too, but evenly spread. Real grey is mostly of one brightness.
        val neutrals = shades.sum()
        val spread = (0 until 9).maxOf { shades[it] + shades[it + 1] } < 0.4f * neutrals
        val isBlack = share(HueBucket.BLACK) >= 0.8f * share(HueBucket.GREY) || (spread && shades.take(3).sum() > 0.2f * neutrals)
        val neutral = if (isBlack) HueBucket.BLACK else HueBucket.GREY
        val neutralShare = if (spread) neutrals / rest else share(neutral)
        val result = LinkedHashSet<HueBucket>()
        // On black, even a small logo is what people remember.
        val enough = if (neutral == HueBucket.BLACK) 0.05f else 0.1f
        if (colored < 0.25f || (neutralShare > 0.55f && neutralShare > share(hue))) result += neutral
        if (colored >= enough) {
            result += hue
            // Between neighbouring cool colors, only the average below decides.
            val neighbours = setOf(hue, secondHue).let { it == setOf(HueBucket.GREEN, HueBucket.TEAL) || it == setOf(HueBucket.TEAL, HueBucket.BLUE) }
            if (!neighbours && share(secondHue) > 0.6f * share(hue)) result += secondHue
            if (cool > 0) {
                val average = coolHue / cool
                if (hue == HueBucket.BLUE && average < 198f) result += HueBucket.TEAL
                // Blue is the fullest section by far, so anything that is nearly teal stays out of it.
                if (hue == HueBucket.BLUE && average < 194f) result -= HueBucket.BLUE
                if (hue == HueBucket.TEAL && average < 163f) result += HueBucket.GREEN
                if (hue == HueBucket.GREEN && average > 146f) result += HueBucket.TEAL
            }
        }
        return result.take(2)
    }

    /** The bucket of one pixel, or null for white. */
    private fun bucketOf(hue: Float, saturation: Float, value: Float): HueBucket? {
        val chroma = saturation * value
        return when {
            value < 0.18f || (value < 0.22f && saturation > 0.25f) -> HueBucket.BLACK
            value < 0.36f && chroma < 0.13f -> HueBucket.GREY
            chroma < 0.1f || saturation < 0.12f -> if (value > 0.86f) null else HueBucket.GREY
            saturation < 0.22f && value < 0.8f -> HueBucket.GREY
            hue < 14f || hue >= 342f -> HueBucket.RED
            hue < 42f -> HueBucket.ORANGE
            hue < 68f -> HueBucket.YELLOW
            hue < 155f -> HueBucket.GREEN
            hue < 191f -> HueBucket.TEAL
            hue < 252f -> HueBucket.BLUE
            else -> HueBucket.PURPLE_PINK
        }
    }
}
