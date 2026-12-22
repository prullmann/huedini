package app.lawnchair.smartdock

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * The panel that grows out of a dock button, and the letters, colors or categories in it.
 *
 * All sizes are in dp: the caller scales the canvas. Drawing allocates nothing, because this runs on every frame of a
 * drag.
 */
class DockBlob {
    // How wide and high the panel is, where its stem is, where it bulges and by how much.
    val width = Spring(210f, 17f, 0.002f)
    val height = Spring(330f, 19f, 0.002f)
    val stemLeft = Spring(300f, 24f)
    val stemRight = Spring(300f, 24f)
    val bulgeX = Spring(700f, 42f)
    val bulge = Spring(380f, 19f)

    // Where the letters and colors spread apart, and how much.
    val focus = Spring(900f, 55f)
    val spread = Spring(420f, 27f, 0.002f)

    // The highlight behind a category, how firmly it is held, and the drop that follows the finger away from it.
    val markX = Spring(520f, 32f)
    val markY = Spring(520f, 32f)
    val markSize = Spring(420f, 22f, 0.002f)
    val hold = Spring(420f, 20f, 0.002f)
    val dropX = Spring(1400f, 70f)
    val dropY = Spring(1400f, 70f)
    val dropSize = Spring(500f, 32f, 0.002f)

    val springs = arrayOf(
        width, height, stemLeft, stemRight, bulgeX, bulge, focus, spread,
        markX, markY, markSize, hold, dropX, dropY, dropSize,
    )

    private val shape = Path()
    private val neck = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = semiBold
    }
    private val arc = RectF()
    private val warp = Warp()

    fun draw(canvas: Canvas, geometry: DockGeometry, mode: Int, sections: List<DockSection>, selected: Int) {
        buildShape(geometry, mode)
        fill.color = COLOR
        canvas.drawPath(shape, fill)
        val show = ((width.value - 0.25f) / 0.6f).coerceIn(0f, 1f)
        if (show <= 0f || sections.isEmpty()) return
        canvas.save()
        if (width.value < 0.97f) canvas.clipPath(shape)
        if (mode == DockGeometry.CATEGORIES) {
            drawCategories(canvas, geometry, sections, show)
        } else {
            drawSlider(canvas, geometry, mode, sections, selected, show)
        }
        canvas.restore()
    }

    private fun drawSlider(canvas: Canvas, g: DockGeometry, mode: Int, sections: List<DockSection>, selected: Int, show: Float) {
        val n = sections.size
        val slot = (g.width - 2 * DockGeometry.SLIDER_MARGIN) / n
        val crowded = min(1f, slot / 13f)
        val baseline = g.panelBottom - 31f
        warp.set(n, focus.value, 1.1f * spread.value)
        val alpha = (255 * show).toInt()
        for (i in 0 until n) {
            val x = DockGeometry.SLIDER_MARGIN + warp.at(i + 0.5f) * slot
            val near = (i + 0.5f - focus.value) / 1.25f
            val lift = spread.value * exp(-near * near)
            val y = baseline - lift * 46f
            if (mode == DockGeometry.LETTERS) {
                // Whole half-steps let the glyph cache work while the letters grow.
                text.textSize = ((16f * crowded + lift * (38f - 16f * crowded)) * 2).toInt() / 2f
                text.color = if (selected >= 0 && i != selected) 0xFFCDD6F2.toInt() else Color.WHITE
                text.alpha = alpha
                canvas.drawText(sections[i].label, x, y + text.textSize * 0.35f, text)
                continue
            }
            val radius = min(12f, slot * 0.42f) * (1 + lift * 0.95f)
            val swatch = sections[i].swatch
            if (swatch != null) {
                fill.color = swatch
                fill.alpha = alpha
                canvas.drawCircle(x, y, radius, fill)
                sections[i].secondSwatch?.let {
                    arc.set(x - radius, y - radius, x + radius, y + radius)
                    fill.color = it
                    fill.alpha = alpha
                    canvas.drawArc(arc, -45f, 180f, true, fill)
                }
            } else {
                arc.set(x - radius, y - radius, x + radius, y + radius)
                for (j in WHEEL.indices) {
                    fill.color = WHEEL[j]
                    fill.alpha = alpha
                    canvas.drawArc(arc, j * 90f - 45f, 90f, true, fill)
                }
            }
            stroke.strokeWidth = if (i == selected) 3f else 1.2f
            stroke.color = if (i == selected) Color.WHITE else 0x8CFFFFFF.toInt()
            stroke.alpha = stroke.alpha * alpha / 255
            canvas.drawCircle(x, y, radius, stroke)
        }
    }

    private fun drawCategories(canvas: Canvas, g: DockGeometry, sections: List<DockSection>, show: Float) {
        val held = hold.value.coerceIn(0f, 1f)
        val radius = markSize.value * (33f + 3f * hold.value)
        if (dropSize.value > 0.02f) {
            fill.color = 0xFF8FA2EA.toInt()
            val r = 17f * dropSize.value
            drawNeck(canvas, markX.value, markY.value, radius, dropX.value, dropY.value, r)
            canvas.drawCircle(dropX.value, dropY.value, r, fill)
        }
        fill.color = Color.rgb(mix(84, 255, held), mix(106, 255, held), mix(204, 255, held))
        if (radius > 0f) canvas.drawCircle(markX.value, markY.value, radius, fill)
        text.textSize = 12f
        for (i in sections.indices) {
            val section = sections[i]
            val x = g.tileX(i)
            val restY = g.tileY(i)
            val y = restY + (1 - show) * 26f
            val marked = held > 0.5f && hypot(markX.value - x, markY.value - restY) < 24f
            val color = if (marked) 0xFF141C3A.toInt() else Color.WHITE
            fill.color = color
            fill.alpha = (255 * show).toInt()
            text.color = color
            text.alpha = fill.alpha
            val lines = section.lines
            canvas.save()
            canvas.translate(x - 11f, y - if (lines.size > 1) 26f else 20f)
            canvas.scale(0.917f, 0.917f)
            section.glyph?.let { canvas.drawPath(Glyphs.path(it), fill) }
            canvas.restore()
            for (line in lines.indices) {
                canvas.drawText(lines[line], x, y + (if (lines.size > 1) 9f else 15f) + line * 13f, text)
            }
        }
    }

    /** One closed outline: the panel with its bulge, a soft neck, and the button it grew out of. */
    private fun buildShape(g: DockGeometry, mode: Int) {
        val by = g.buttonTop
        val pb = g.panelBottom
        val pt = g.panelTop(mode)
        val w = width.value
        val h = height.value
        val bl = stemLeft.value
        val br = stemRight.value
        val bb = by + DockGeometry.BUTTON_HEIGHT
        val l = max(3f, bl + (8f - bl) * w)
        val r = min(g.width - 3f, br + (g.width - 8f - br) * w)
        val t = by + (pt - by) * h
        val b = max(t + 20f, by + (pb - by) * h)
        val corner = min(30f, (b - t) / 2)
        shape.rewind()
        var lastX = 0f
        var lastY = 0f
        for (i in 0..EDGE_STEPS) {
            val u = i / EDGE_STEPS.toFloat()
            // More points where the corners curve.
            val along = when {
                u < 0.12f -> u * u / 0.24f
                u > 0.88f -> 1 - (1 - u) * (1 - u) / 0.24f
                else -> (u - 0.06f) / 0.88f
            }
            val x = l + (r - l) * along
            val inset = min(x - l, r - x)
            val round = if (inset < corner) corner - sqrt(max(0f, corner * corner - (corner - inset) * (corner - inset))) else 0f
            val d = (x - bulgeX.value) / 33f
            val y = t + round - bulge.value * exp(-d * d)
            // Curves between the midpoints keep the outline round without needing more points.
            if (i == 0) shape.moveTo(x, y) else shape.quadTo(lastX, lastY, (lastX + x) / 2, (lastY + y) / 2)
            lastX = x
            lastY = y
        }
        shape.lineTo(lastX, lastY)
        val flare = 14f * h.coerceIn(0f, 1f)
        val rb = DockGeometry.BUTTON_HEIGHT / 2
        if (br + flare + corner < r) {
            shape.lineTo(r, b - corner)
            shape.quadTo(r, b, r - corner, b)
            shape.lineTo(br + flare, b)
            shape.quadTo(br, b, br, b + flare)
        } else {
            shape.lineTo(r, b - 8f)
            shape.quadTo(r, b + 4f, br, b + 12f)
        }
        shape.lineTo(br, bb - rb)
        shape.quadTo(br, bb, br - rb, bb)
        shape.lineTo(bl + rb, bb)
        shape.quadTo(bl, bb, bl, bb - rb)
        if (bl - flare - corner > l) {
            shape.lineTo(bl, b + flare)
            shape.quadTo(bl, b, bl - flare, b)
            shape.lineTo(l + corner, b)
            shape.quadTo(l, b, l, b - corner)
        } else {
            shape.lineTo(bl, b + 12f)
            shape.quadTo(l, b + 4f, l, b - 8f)
        }
        shape.close()
    }

    /** A bridge between two circles that thins as they part. */
    private fun drawNeck(canvas: Canvas, x1: Float, y1: Float, r1: Float, x2: Float, y2: Float, r2: Float) {
        val dx = x2 - x1
        val dy = y2 - y1
        val d = hypot(dx, dy)
        if (d < 2f) return
        val nx = -dy / d
        val ny = dx / d
        val waist = min(r1, r2) * max(0.12f, 1 - d / 170f)
        val mx = (x1 + x2) / 2
        val my = (y1 + y2) / 2
        val a = r1 * 0.8f
        val b = r2 * 0.85f
        neck.rewind()
        neck.moveTo(x1 + nx * a, y1 + ny * a)
        neck.quadTo(mx + nx * waist, my + ny * waist, x2 + nx * b, y2 + ny * b)
        neck.lineTo(x2 - nx * b, y2 - ny * b)
        neck.quadTo(mx - nx * waist, my - ny * waist, x1 - nx * a, y1 - ny * a)
        neck.close()
        canvas.drawPath(neck, fill)
    }

    private fun mix(from: Int, to: Int, amount: Float) = (from + (to - from) * amount).toInt()

    companion object {
        const val COLOR = 0xFF2F3D74.toInt()
        private const val EDGE_STEPS = 44
        private val WHEEL = intArrayOf(0xFF4285F4.toInt(), 0xFF34A853.toInt(), 0xFFFBBC04.toInt(), 0xFFEA4335.toInt())

        val semiBold: Typeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(Typeface.DEFAULT, 600, false)
        } else {
            Typeface.DEFAULT_BOLD
        }
    }
}

/** Spreads slider items apart near the finger. The one under the finger stays put, and so do both ends. */
class Warp {
    private var n = 0
    private var center = 0f
    private var amount = 0f
    private var atCenter = 0f
    private var atEnd = 0f

    fun set(count: Int, center: Float, amount: Float) {
        n = count
        this.center = center
        this.amount = amount
        atCenter = raw(center)
        atEnd = raw(count.toFloat())
    }

    fun at(x: Float): Float = when {
        amount == 0f -> x
        x <= center -> if (atCenter != 0f) raw(x) * center / atCenter else 0f
        atEnd == atCenter -> x
        else -> center + (raw(x) - atCenter) * (n - center) / (atEnd - atCenter)
    }

    private fun raw(x: Float) = x + amount * WIDTH * 0.886f * (tanh((x - center) / WIDTH * 1.2f) + tanh(center / WIDTH * 1.2f))

    private companion object {
        const val WIDTH = 1.3f
    }
}

/** Where everything sits, in dp. */
class DockGeometry {
    var width = 390f
        private set
    var height = 844f
        private set
    var top = 24f
        private set
    var buttonTop = 0f
        private set
    val panelBottom get() = buttonTop - 10f
    val googleTop get() = panelBottom - BUTTON_HEIGHT
    val homeBottom get() = googleTop - 10f

    private var columns = 5
    private var rows = 2

    fun set(width: Float, height: Float, insetTop: Float, insetBottom: Float) {
        this.width = width
        this.height = height
        top = insetTop
        buttonTop = height - insetBottom - BOTTOM_GAP - BUTTON_HEIGHT
    }

    fun setCategoryCount(count: Int) {
        rows = if (count > 5) 2 else 1
        columns = max(1, (count + rows - 1) / rows)
    }

    val categoryColumns get() = columns

    fun panelTop(mode: Int): Float = panelBottom - when {
        mode != CATEGORIES -> 62f
        rows > 1 -> 148f
        else -> 78f
    }

    fun tileX(i: Int) = 12f + (width - 24f) / columns * (i % columns + 0.5f)

    fun tileY(i: Int) = panelTop(CATEGORIES) + 39f + if (i >= columns) 70f else 0f

    fun itemX(mode: Int, i: Int, count: Int) = if (mode == CATEGORIES) tileX(i) else SLIDER_MARGIN + (width - 2 * SLIDER_MARGIN) / count * (i + 0.5f)

    companion object {
        const val LETTERS = 0
        const val COLORS = 1
        const val CATEGORIES = 2
        const val SLIDER_MARGIN = 14f
        const val BUTTON_HEIGHT = 50f
        const val BOTTOM_GAP = 10f

        /** What the dock and the search bar take from the home screen, without the navigation bar. */
        const val RESERVED_DP = BOTTOM_GAP + BUTTON_HEIGHT + 10f + BUTTON_HEIGHT + 10f
    }
}
