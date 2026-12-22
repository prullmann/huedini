package app.lawnchair.smartdock

import android.graphics.Bitmap
import android.graphics.Color
import androidx.annotation.StringRes
import androidx.core.graphics.scale
import com.android.launcher3.R
import kotlin.math.max

/** A stop on the color slider. The order here is the order on screen. */
enum class HueBucket(@StringRes val label: Int, val swatch: Int?) {
    RED(R.string.smart_dock_color_red, 0xFFE5322D.toInt()),
    ORANGE(R.string.smart_dock_color_orange, 0xFFFB7A1E.toInt()),
    YELLOW(R.string.smart_dock_color_yellow, 0xFFFFCB1F.toInt()),
    GREEN(R.string.smart_dock_color_green, 0xFF2BAE4A.toInt()),
    LIGHT_BLUE(R.string.smart_dock_color_light_blue, 0xFF2C9DF2.toInt()),
    DARK_BLUE(R.string.smart_dock_color_dark_blue, 0xFF1F4FB8.toInt()),
    PURPLE(R.string.smart_dock_color_purple, 0xFF7C4DF0.toInt()),
    PINK(R.string.smart_dock_color_pink, 0xFFF062A4.toInt()),
    BLACK(R.string.smart_dock_color_black, 0xFF1B1C20.toInt()),
    GREY(R.string.smart_dock_color_grey, 0xFF8A8F98.toInt()),
    WHITE(R.string.smart_dock_color_white, 0xFFFFFFFF.toInt()),
    MULTI(R.string.smart_dock_color_multi, null),
}

object IconColors {
    private const val SIZE = 40

    /** Shades that people see as one color when deciding whether an icon is colorful. */
    private val families = listOf(
        listOf(HueBucket.RED, HueBucket.PINK),
        listOf(HueBucket.ORANGE, HueBucket.YELLOW),
        listOf(HueBucket.GREEN),
        listOf(HueBucket.LIGHT_BLUE, HueBucket.DARK_BLUE),
        listOf(HueBucket.PURPLE),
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
        for (pixel in pixels) {
            if (Color.alpha(pixel) < 160) continue
            opaque++
            Color.colorToHSV(pixel, hsv)
            counts[bucketOf(hsv[0], hsv[1], hsv[2]).ordinal]++
        }
        if (opaque == 0) return listOf(HueBucket.GREY)
        fun share(bucket: HueBucket) = counts[bucket.ordinal] / opaque.toFloat()

        val colored = hues.sumOf { share(it).toDouble() }.toFloat()
        if (colored > 0.12f) {
            val familyShares = families.map { family -> family.sumOf { share(it).toDouble() }.toFloat() / colored }
            if (familyShares.count { it > 0.1f } >= 3 && familyShares.max() < 0.62f) return listOf(HueBucket.MULTI)
        }

        val hue = hues.maxBy(::share)
        val white = share(HueBucket.WHITE)
        val black = share(HueBucket.BLACK)
        val grey = share(HueBucket.GREY)
        val strongestNeutral = max(white, max(black, grey))
        return when {
            // Mostly white: people remember the logo's color as well as the white around it.
            white >= 0.4f && white >= strongestNeutral ->
                if (share(hue) > 0.05f) listOf(hue, HueBucket.WHITE) else listOf(HueBucket.WHITE)

            share(hue) >= strongestNeutral || colored > 0.4f -> listOf(hue)

            black >= strongestNeutral -> listOf(HueBucket.BLACK)

            white >= strongestNeutral -> listOf(HueBucket.WHITE)

            else -> listOf(HueBucket.GREY)
        }
    }

    private fun bucketOf(hue: Float, saturation: Float, value: Float): HueBucket = when {
        value < 0.2f || (value < 0.3f && saturation < 0.35f) -> HueBucket.BLACK

        saturation < 0.14f -> if (value > 0.85f) HueBucket.WHITE else HueBucket.GREY

        saturation < 0.25f && value < 0.75f -> HueBucket.GREY

        hue < 14f || hue >= 346f -> HueBucket.RED

        hue < 42f -> HueBucket.ORANGE

        hue < 66f -> HueBucket.YELLOW

        hue < 170f -> HueBucket.GREEN

        // Blue is by far the most common icon color, so it gets two stops.
        hue < 205f -> if (value > 0.55f) HueBucket.LIGHT_BLUE else HueBucket.DARK_BLUE

        hue < 250f -> if (value > 0.88f && saturation < 0.88f && hue < 222f) HueBucket.LIGHT_BLUE else HueBucket.DARK_BLUE

        hue < 292f -> HueBucket.PURPLE

        else -> HueBucket.PINK
    }
}
