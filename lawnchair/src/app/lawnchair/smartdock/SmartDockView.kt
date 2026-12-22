package app.lawnchair.smartdock

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.core.content.edit
import androidx.core.graphics.withSave
import androidx.lifecycle.lifecycleScope
import app.lawnchair.LawnchairLauncher
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import app.lawnchair.qsb.LawnQsbLayout
import app.lawnchair.qsb.providers.Google
import com.android.launcher3.BubbleTextView
import com.android.launcher3.CellLayout
import com.android.launcher3.Insettable
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.allapps.AllAppsStore
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.popup.PopupContainerWithArrow
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.touch.ItemClickHandler
import com.android.launcher3.util.OnboardingPrefs
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Home screen dock: likely apps, three buttons to find an app by letter, color or category, and the Google bar.
 *
 * One finger can go from a button, over a letter, color or category, to an app without lifting. Everything is drawn on
 * one canvas, so that sliding over the letters never has to inflate or lay out views.
 */
@SuppressLint("ViewConstructor")
class SmartDockView(private val launcher: LawnchairLauncher) :
    FrameLayout(launcher),
    Insettable,
    AllAppsStore.OnUpdateListener,
    StateManager.StateListener<LauncherState>,
    ViewTreeObserver.OnGlobalLayoutListener {

    private class Cell(val app: AppInfo, val badge: String?, val x: Float, val y: Float, val w: Float, val h: Float, val size: Float)

    private class Slot(val x: Float, val y: Float, val w: Float, val h: Float, val size: Float)

    private class DockButton(val mode: Int, val x: Float, val w: Float, val label: String)

    private enum class From { DOCK, GOOGLE, LINE, PANEL, APP, BLANK }

    /** The finger that is down, from the first touch until it lifts. */
    private class Touch(val x: Float, val y: Float, val from: From) {
        var refX = x
        var refY = y
        var stillX = Float.NaN
        var stillY = Float.NaN
        var moved = false

        /** Where the finger is now. */
        var nowX = x
        var nowY = y

        /** The finger pulls the list of apps. */
        var scrolling = false
        var scrollFrom = 0f

        /** The finger has left the buttons upwards. */
        var up = false

        /** A letter or color was really chosen, not just passed on the way up. */
        var set = false

        /** The finger is among the apps. */
        var out = false

        /** A category is held since the finger paused here. */
        var locked = false
        var lockX = 0f
        var lockY = 0f

        /** When the hold ends, or 0 while the finger still rests on the category. */
        var lockUntil = 0L
    }

    private val dp = resources.displayMetrics.density
    private val geometry = DockGeometry()
    private val blob = DockBlob()
    private val dim = Spring(320f, 36f, 0.002f)
    private val grow = Spring(700f, 40f, 0.002f)
    private val history = LaunchHistory(launcher)
    private val prefs = launcher.getSharedPreferences("smart_dock", 0)
    private val touchSlop = ViewConfiguration.get(launcher).scaledTouchSlop / dp

    private var index = SmartDockIndex.EMPTY
    private var indexJob: Job? = null
    private var likelySince = 0L
    private var buttons = emptyList<DockButton>()
    private var cells = emptyList<Cell>()
    private var insets = Rect()

    // The list of apps grows upwards from [listBottom]. Pulling it down brings back what ran off at [listTop].
    private var listTop = 0f
    private var listBottom = 0f
    private var scroll = 0f
    private var scrollMax = 0f
    private var fling = 0f
    private var velocity: VelocityTracker? = null

    private var mode = HOME
    private var drawnMode = HOME
    private var selected = -1
    private var hot = -1
    private var rowsWanted = prefs.getInt(KEY_ROWS, 3)
    private var lineY = 0f
    private var fittingRows = 0

    private var touch: Touch? = null
    private var forwarding = false
    private var lastFrame = 0L
    private var frameScheduled = false

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * dp
        color = Color.WHITE
        setShadowLayer(3f * dp, 0f, dp, 0x99000000.toInt())
    }
    private val rect = RectF()
    private val icons = HashMap<AppInfo, Drawable>()
    private val labels = HashMap<Pair<AppInfo, Int>, StaticLayout>()
    private val googleLogo = launcher.getDrawable(R.drawable.ic_super_g_color)
    private val googleMic = launcher.getDrawable(R.drawable.ic_mic_color)
    private val googleLens = launcher.getDrawable(R.drawable.ic_lens_color)

    /** An invisible real icon. It is where launch animations start and long-press menus point to. */
    private val proxy: BubbleTextView = launcher.layoutInflater
        .inflate(R.layout.all_apps_icon, this, false) as BubbleTextView

    private val settle = Runnable { touch?.let(::onRest) }
    private val longPress = Runnable { showMenu() }
    private val frame = Choreographer.FrameCallback(::onFrame)

    val isOpen get() = mode != HOME

    init {
        setWillNotDraw(false)
        proxy.alpha = 0f
        proxy.setCenterVertically(false)
        proxy.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(proxy, LayoutParams(1, 1))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            requestedFrameRate = REQUESTED_FRAME_RATE_CATEGORY_HIGH
        }
    }

    // region Launcher events

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        launcher.appsView.appsStore.addUpdateListener(this)
        launcher.stateManager.addStateListener(this)
        viewTreeObserver.addOnGlobalLayoutListener(this)
        launcher.workspace.setOnScrollChangeListener { _, _, _, _, _ -> if (!isOpen) invalidate() }
        onAppsUpdated()
    }

    override fun onDetachedFromWindow() {
        launcher.appsView.appsStore.removeUpdateListener(this)
        launcher.stateManager.removeStateListener(this)
        viewTreeObserver.removeOnGlobalLayoutListener(this)
        launcher.workspace.setOnScrollChangeListener(null)
        Choreographer.getInstance().removeFrameCallback(frame)
        frameScheduled = false
        super.onDetachedFromWindow()
    }

    override fun onAppsUpdated() {
        val apps = visibleApps()
        rebuild { SmartDockIndex.build(launcher.applicationContext, apps, history) }
    }

    private fun visibleApps(): List<AppInfo> {
        val userCache = UserCache.INSTANCE.get(launcher)
        val hidden = PreferenceManager2.getInstance(launcher).hiddenApps.firstCached()
        return launcher.appsView.appsStore.apps.filter {
            it.toComponentKey().toString() !in hidden && !userCache.getUserInfo(it.user).isPrivate
        }
    }

    private fun rebuild(build: () -> SmartDockIndex) {
        indexJob?.cancel()
        likelySince = SystemClock.elapsedRealtime()
        indexJob = launcher.lifecycleScope.launch {
            val built = withContext(Dispatchers.Default) { build() }
            // Keep what is on screen while a finger is on it.
            while (touch != null) kotlinx.coroutines.delay(200)
            if (built.apps !== index.apps) {
                icons.clear()
                labels.clear()
            }
            index = built
            geometry.setCategoryCount(index.categories.size)
            if (isOpen && selected >= sections(mode).size) selected = -1
            layoutContent()
        }
    }

    override fun onStateTransitionStart(toState: LauncherState) {
        animate().cancel()
        if (toState == LauncherState.NORMAL) {
            visibility = VISIBLE
            animate().alpha(1f).setDuration(150).start()
        } else {
            goHome(animated = false)
            animate().alpha(0f).setDuration(100).withEndAction { visibility = INVISIBLE }.start()
        }
    }

    /** Widgets decide how many rows of likely apps fit, so check again whenever something was laid out. */
    override fun onGlobalLayout() {
        if (!isOpen && touch == null && rowsThatFit() != fittingRows) layoutContent()
    }

    override fun setInsets(insets: Rect) {
        this.insets = Rect(insets)
        updateGeometry()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateGeometry()
    }

    private fun updateGeometry() {
        if (width == 0 || height == 0) return
        geometry.set(width / dp, height / dp, insets.top / dp, insets.bottom / dp)
        val free = geometry.width - 24f - HOME_BUTTON_WIDTH - 24f
        var x = 12f + HOME_BUTTON_WIDTH + 8f
        buttons = listOf(DockButton(HOME, 12f, HOME_BUTTON_WIDTH, "")) +
            listOf(0.27f to R.string.smart_dock_letters, 0.33f to R.string.smart_dock_colors, 0.40f to R.string.smart_dock_categories)
                .mapIndexed { i, (share, label) ->
                    DockButton(i, x, free * share, context.getString(label)).also { x += it.w + 8f }
                }
        labels.clear()
        goHome(animated = false)
    }

    /** Called when another app covers the launcher, so that home is home when the user comes back. */
    fun onHidden() {
        goHome(animated = false)
        updateLikelyApps()
    }

    /** Called when the launcher is back. Other apps may have been used since, and the time of day counts too. */
    fun onShown() {
        if (SystemClock.elapsedRealtime() - likelySince > LIKELY_FRESH_MS) updateLikelyApps()
    }

    fun isPinned(app: AppInfo) = history.pinned.isPinned(app)

    fun togglePin(app: AppInfo) {
        history.pinned.toggle(app)
        updateLikelyApps()
    }

    private fun updateLikelyApps() {
        // A full rebuild that is still running brings the likely apps along.
        if (indexJob?.isActive == true || index.apps.isEmpty()) return
        val current = index
        rebuild { current.ranked(launcher.applicationContext, history) }
    }

    /** Closes the letters, colors or categories. Returns whether there was anything to close. */
    fun goHome(animated: Boolean = true): Boolean {
        val wasOpen = isOpen
        cancelTouch()
        if (wasOpen) setMode(HOME) else layoutContent()
        if (!animated) {
            blob.springs.forEach { it.snapTo(it.target) }
            dim.snapTo(dim.target)
            drawnMode = HOME
            launcher.workspace?.alpha = 1f
            invalidate()
        }
        return wasOpen
    }

    fun openLetters() {
        if (mode != DockGeometry.LETTERS) setMode(DockGeometry.LETTERS)
    }

    // endregion
    // region Content

    private fun sections(mode: Int) = when (mode) {
        DockGeometry.LETTERS -> index.letters
        DockGeometry.COLORS -> index.colors
        DockGeometry.CATEGORIES -> index.categories
        else -> emptyList()
    }

    private fun rowsThatFit(): Int {
        val lowest = maxOf(lowestWidget(), geometry.top + 8f)
        return floor((geometry.homeBottom - lowest - LINE_SPACE) / PITCH).toInt().coerceIn(0, 6)
    }

    /** The bottom of the lowest widget on the first page. */
    private fun lowestWidget(): Float {
        val page = launcher.workspace?.getChildAt(0) as? CellLayout ?: return 0f
        val items = page.shortcutsAndWidgets
        var bottom = 0
        for (i in 0 until items.childCount) {
            val child = items.getChildAt(i)
            if (child.visibility != GONE) bottom = maxOf(bottom, child.bottom)
        }
        return if (bottom == 0) 0f else (page.top + items.top + bottom) / dp
    }

    private fun layoutContent() {
        hot = -1
        grow.snapTo(0f)
        scroll = 0f
        scrollMax = 0f
        fling = 0f
        if (isOpen) {
            val section = sections(mode).getOrNull(selected)
            cells = if (section == null) {
                emptyList()
            } else {
                listTop = geometry.top + if (mode == DockGeometry.LETTERS) 124f else 100f
                listBottom = geometry.panelTop(mode) - if (mode == DockGeometry.CATEGORIES) 14f else 54f
                scrollMax = maxOf(0f, ceil(section.apps.size / COLUMNS.toFloat()) * PITCH - (listBottom - listTop))
                val finger = geometry.itemX(mode, selected, sections(mode).size)
                grid(section.apps.size, listBottom, finger).mapIndexed { i, s -> Cell(section.apps[i], null, s.x, s.y, s.w, s.h, s.size) }
            }
        } else {
            fittingRows = rowsThatFit()
            val rows = min(rowsWanted, fittingRows)
            val apps = index.likely.take(rows * COLUMNS)
            cells = grid(apps.size, geometry.homeBottom, null).mapIndexed { i, s ->
                val badge = if (apps[i].isPinned) {
                    Glyphs.PIN
                } else if (apps[i].isNew) {
                    Glyphs.STAR
                } else {
                    null
                }
                Cell(apps[i].app, badge, s.x, s.y, s.w, s.h, s.size)
            }
            lineY = geometry.homeBottom - rows * PITCH - 14f
        }
        invalidate()
    }

    /** Rows fill from the bottom. With a [finger], the first app of a row sits in the column nearest to it. */
    private fun grid(count: Int, bottom: Float, finger: Float?): List<Slot> {
        val cellWidth = (geometry.width - 14f) / COLUMNS
        val order = (0 until COLUMNS).toList().let { all ->
            if (finger == null) {
                all
            } else {
                val near = floor((finger - 7f) / cellWidth).toInt().coerceIn(0, COLUMNS - 1)
                all.sortedWith(compareBy({ abs(it - near) }, { it }))
            }
        }
        return List(count) { i ->
            Slot(7f + cellWidth * (order[i % COLUMNS] + 0.5f), bottom - (i / COLUMNS + 0.5f) * PITCH, cellWidth, PITCH, ICON_SIZE)
        }
    }

    /** How visible a cell is. Rows fade where they run off under the title or down to the dock. */
    private fun visibility(cell: Cell): Float {
        if (!isOpen || scrollMax == 0f) return 1f
        val top = cell.y - cell.h / 2 + scroll
        val above = (top - listTop + FADE) / FADE
        val below = 1 - (top + cell.h - listBottom) / FADE
        return min(above, below).coerceIn(0f, 1f)
    }

    private fun scrollTo(to: Float): Boolean {
        val next = to.coerceIn(0f, scrollMax)
        if (next == scroll) return false
        scroll = next
        invalidate()
        return true
    }

    /** Lets the list coast after a pull, and moves it while a dragging finger is at its upper or lower end. */
    private fun stepScroll(dt: Float): Boolean {
        if (scrollMax == 0f) return false
        if (fling != 0f) {
            if (!scrollTo(scroll + fling * dt)) fling = 0f
            fling *= exp(-3.2f * dt)
            if (abs(fling) < 12f) fling = 0f
            return fling != 0f
        }
        val speed = edgeSpeed()
        if (speed == 0f || !scrollTo(scroll + speed * dt)) return false
        touch?.let { setHot(cellAt(it.nowX, it.nowY)) }
        return true
    }

    private fun edgeSpeed(): Float {
        val t = touch ?: return 0f
        if (!isOpen || selected < 0 || (t.from != From.DOCK && t.from != From.PANEL) || t.nowY >= geometry.panelTop(mode) - 6f) return 0f
        val up = (listTop + EDGE - t.nowY) / EDGE
        val down = (t.nowY - listBottom + EDGE / 2) / EDGE
        return when {
            up > 0f && scroll < scrollMax -> EDGE_SPEED * up.coerceAtMost(1.5f)
            down > 0f && scroll > 0f -> -EDGE_SPEED * down.coerceAtMost(1f)
            else -> 0f
        }
    }

    // endregion
    // region Drawing

    private fun animateFrames() {
        if (frameScheduled) return
        frameScheduled = true
        lastFrame = 0L
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun onFrame(now: Long) {
        frameScheduled = false
        val dt = if (lastFrame == 0L) 0.008f else ((now - lastFrame) / 1e9f).coerceIn(0.001f, 0.034f)
        lastFrame = now
        var moving = false
        if (ValueAnimator.areAnimatorsEnabled()) {
            for (spring in blob.springs) moving = spring.step(dt) || moving
            moving = dim.step(dt) || moving
            moving = grow.step(dt) || moving
        } else {
            for (spring in blob.springs) spring.snapTo(spring.target)
            dim.snapTo(dim.target)
            grow.snapTo(grow.target)
        }
        moving = stepScroll(dt) || moving
        if (mode == HOME && !moving) drawnMode = HOME
        launcher.workspace?.alpha = 1f - dim.value.coerceIn(0f, 1f)
        invalidate()
        if (moving) {
            frameScheduled = true
            Choreographer.getInstance().postFrameCallback(frame)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val open = dim.value.coerceIn(0f, 1f)
        if (open > 0f) canvas.drawColor(Color.argb((184 * open).toInt(), 8, 12, 28))
        canvas.withSave {
            scale(dp, dp)
            if (isOpen) drawTitle(this, open)
            drawGoogleBar(this)
            drawDockBackground(this)
            if (drawnMode != HOME) blob.draw(this, geometry, drawnMode, sections(drawnMode), selected)
            drawDockLabels(this)
            if (isOpen) {
                drawCells(this, 1f)
            } else {
                // Likely apps belong to the first page and move along with it.
                translate(-(launcher.workspace?.scrollX ?: 0) / dp, 0f)
                drawLine(this, 1f - open)
                drawCells(this, 1f - open)
            }
        }
    }

    private fun drawTitle(canvas: Canvas, alpha: Float) {
        val section = sections(mode).getOrNull(selected)
        val top = geometry.top + 20f
        text.typeface = DockBlob.semiBold
        text.textAlign = Paint.Align.LEFT
        text.color = Color.WHITE
        text.alpha = (255 * alpha).toInt()
        if (section == null) {
            text.textSize = 34f
            canvas.drawText(context.getString(ASK[mode]), 24f, top + 32f, text)
            return
        }
        text.textSize = when {
            mode == DockGeometry.LETTERS -> 72f
            else -> 46f
        }
        val room = geometry.width - 48f
        text.measureText(section.label).let { if (it > room) text.textSize *= room / it }
        val baseline = top + text.textSize * 0.78f
        canvas.drawText(section.label, 24f, baseline, text)
        text.textSize = 16f
        text.typeface = null
        text.color = 0xFFC5CEE9.toInt()
        text.alpha = (255 * alpha).toInt()
        canvas.drawText(resources.getQuantityString(R.plurals.smart_dock_apps, section.apps.size, section.apps.size), 25f, baseline + 24f, text)
    }

    private fun drawGoogleBar(canvas: Canvas) {
        val top = geometry.googleTop
        val middle = top + DockGeometry.BUTTON_HEIGHT / 2
        fill.color = Color.WHITE
        rect.set(12f, top, geometry.width - 12f, top + DockGeometry.BUTTON_HEIGHT)
        canvas.drawRoundRect(rect, 25f, 25f, fill)
        drawIcon(canvas, googleLogo, 40f, middle, 24f, 255)
        drawIcon(canvas, googleMic, geometry.width - 78f, middle, 24f, 255)
        drawIcon(canvas, googleLens, geometry.width - 38f, middle, 24f, 255)
    }

    private fun drawIcon(canvas: Canvas, icon: Drawable?, x: Float, y: Float, size: Float, alpha: Int) {
        icon ?: return
        canvas.withSave {
            // Drawables render best at whole pixels, so leave the dp scale.
            translate(x - size / 2, y - size / 2)
            scale(1 / dp, 1 / dp)
            val px = (size * dp).roundToInt()
            icon.setBounds(0, 0, px, px)
            icon.alpha = alpha
            icon.draw(this)
        }
    }

    private fun drawDockBackground(canvas: Canvas) {
        fill.color = BUTTON_COLOR
        for (button in buttons) {
            if (button.mode == drawnMode && isOpen) continue
            rect.set(button.x, geometry.buttonTop, button.x + button.w, geometry.buttonTop + DockGeometry.BUTTON_HEIGHT)
            canvas.drawRoundRect(rect, 25f, 25f, fill)
        }
    }

    private fun drawDockLabels(canvas: Canvas) {
        val middle = geometry.buttonTop + DockGeometry.BUTTON_HEIGHT / 2
        text.typeface = DockBlob.semiBold
        text.textAlign = Paint.Align.LEFT
        text.textSize = 15f
        text.color = Color.WHITE
        for (button in buttons) {
            val center = button.x + button.w / 2
            if (button.mode == HOME) {
                drawGlyph(canvas, Glyphs.HOME, center, middle, 24f)
                continue
            }
            val labelWidth = text.measureText(button.label)
            val iconSpace = if (button.mode == DockGeometry.LETTERS) 0f else 26f
            val start = center - (labelWidth + iconSpace) / 2
            when (button.mode) {
                DockGeometry.COLORS -> drawWheel(canvas, start + 9.5f, middle, 9.5f)
                DockGeometry.CATEGORIES -> drawGlyph(canvas, Glyphs.SHAPES, start + 9.5f, middle, 19f)
            }
            canvas.drawText(button.label, start + iconSpace, middle + 5.4f, text)
        }
    }

    private fun drawGlyph(canvas: Canvas, glyph: String, x: Float, y: Float, size: Float, color: Int = Color.WHITE) {
        fill.color = color
        canvas.withSave {
            translate(x - size / 2, y - size / 2)
            scale(size / 24f, size / 24f)
            drawPath(Glyphs.path(glyph), fill)
        }
    }

    private fun drawWheel(canvas: Canvas, x: Float, y: Float, radius: Float) {
        rect.set(x - radius, y - radius, x + radius, y + radius)
        WHEEL.forEachIndexed { i, color ->
            fill.color = color
            canvas.drawArc(rect, i * 90f - 45f, 90f, true, fill)
        }
    }

    private fun drawLine(canvas: Canvas, visible: Float) {
        val dragged = touch?.from == From.LINE
        fill.color = Color.WHITE
        fill.alpha = ((if (dragged) 255 else 100) * visible).toInt()
        val center = geometry.width / 2
        if (!dragged) {
            rect.set(center - 20f, lineY - 2f, center + 20f, lineY + 2f)
            canvas.drawRoundRect(rect, 2f, 2f, fill)
            return
        }
        canvas.drawRect(24f, lineY - 0.5f, geometry.width - 24f, lineY + 0.5f, fill)
        val rows = min(rowsWanted, fittingRows)
        val label = if (rows == 0) context.getString(R.string.smart_dock_no_apps) else resources.getQuantityString(R.plurals.smart_dock_rows, rows, rows)
        text.typeface = DockBlob.semiBold
        text.textSize = 13f
        text.textAlign = Paint.Align.CENTER
        val half = text.measureText(label) / 2 + 12f
        rect.set(center - half, lineY - 13f, center + half, lineY + 13f)
        canvas.drawRoundRect(rect, 13f, 13f, fill)
        text.color = 0xFF141C3A.toInt()
        canvas.drawText(label, center, lineY + 4.6f, text)
    }

    /** The proxy only says where an app opens from. Closing an app makes it visible again, so it is never drawn. */
    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long) = child !== proxy && super.drawChild(canvas, child, drawingTime)

    private fun drawCells(canvas: Canvas, visible: Float) {
        if (visible <= 0f) return
        canvas.withSave {
            if (isOpen) translate(0f, scroll)
            for (i in cells.indices) {
                val alpha = (255 * visible * visibility(cells[i])).toInt()
                if (i != hot && alpha > 0) drawCell(this, cells[i], alpha, 0f)
            }
            cells.getOrNull(hot)?.let { drawCell(this, it, (255 * visible).toInt(), grow.value) }
        }
    }

    private fun drawCell(canvas: Canvas, cell: Cell, alpha: Int, highlight: Float) {
        val iconTop = cell.y - cell.h / 2
        val iconY = iconTop + cell.size / 2
        canvas.withSave {
            if (highlight > 0f) {
                val zoom = 1 + 0.16f * highlight
                scale(zoom, zoom, cell.x, cell.y)
            }
            drawIcon(this, iconOf(cell.app), cell.x, iconY, cell.size, alpha)
            if (highlight > 0f) {
                stroke.color = Color.WHITE
                stroke.alpha = (255 * highlight).toInt()
                stroke.strokeWidth = 3f
                drawCircle(cell.x, iconY, cell.size / 2 + 4.5f, stroke)
            }
            val label = labelOf(cell)
            withSave {
                translate(cell.x, iconTop + cell.size + 5f)
                scale(1 / dp, 1 / dp)
                translate(-label.width / 2f, 0f)
                label.paint.alpha = alpha
                label.draw(this)
            }
            drawBadge(this, cell, cell.x + cell.size / 2 - 6f, iconTop + 6f, alpha)
        }
    }

    private fun drawBadge(canvas: Canvas, cell: Cell, x: Float, y: Float, alpha: Int) {
        val dot = launcher.getDotInfoForItem(cell.app)
        if (cell.badge == null && dot == null) return
        fill.color = when (cell.badge) {
            Glyphs.STAR -> 0xFFFFD54A.toInt()
            Glyphs.PIN -> 0xFFC5CEE9.toInt()
            else -> 0xFFE5484D.toInt()
        }
        fill.alpha = alpha
        canvas.drawCircle(x, y, if (cell.badge != null) 10.5f else 6f, fill)
        cell.badge?.let { drawGlyph(canvas, it, x, y, 14f, 0xFF1B2547.toInt()) }
    }

    private fun iconOf(app: AppInfo) = icons.getOrPut(app) { app.newIcon(launcher) }

    private fun labelOf(cell: Cell): StaticLayout {
        val width = ((cell.w - 4f) * dp).toInt()
        return labels.getOrPut(cell.app to width) {
            // Words stay whole: a long one makes the name a little smaller, and only then loses its end.
            val title = cell.app.sortTitle
            val words = title.split(' ')
            val widest = words.maxOf { labelPaint.measureText(it) }
            val paint = if (widest <= width) labelPaint else smallLabel(width / widest)
            val fitting = words.joinToString(" ") { TextUtils.ellipsize(it, paint, width.toFloat(), TextUtils.TruncateAt.END) }
            StaticLayout.Builder.obtain(fitting, 0, fitting.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setIncludePad(false)
                .build()
        }
    }

    private fun smallLabel(scale: Float) = TextPaint(labelPaint).apply {
        // A little less than needed, since rounding could still push the last letter to the next line.
        textSize = labelPaint.textSize * (scale * 0.98f).coerceAtLeast(MIN_LABEL_SCALE)
    }

    // endregion
    // region Choosing

    private fun tick() {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun setMode(next: Int) {
        if (next == mode) {
            if (selected >= 0) unpick()
            return
        }
        val was = mode
        mode = next
        selected = -1
        layoutContent()
        if (next == HOME) {
            dim.target = 0f
            blob.width.target = 0f
            blob.height.target = 0f
            blob.bulge.target = 0f
            blob.spread.target = 0f
        } else {
            drawnMode = next
            val button = buttons[next + 1]
            with(blob) {
                if (was == HOME) {
                    width.snapTo(0f)
                    height.snapTo(0f)
                    stemLeft.snapTo(button.x)
                    stemRight.snapTo(button.x + button.w)
                } else {
                    width.value = 0.72f
                    height.value = 0.8f
                }
                width.target = 1f
                height.target = 1f
                stemLeft.target = button.x
                stemRight.target = button.x + button.w
                // The first swell rises straight out of the button.
                bulgeX.snapTo(button.x + button.w / 2)
                bulge.snapTo(0f)
                bulge.velocity = 520f
                spread.snapTo(0f)
                markSize.snapTo(0f)
                dropSize.snapTo(0f)
                hold.snapTo(0f)
                focus.snapTo(sections(next).size / 2f)
            }
            dim.target = 1f
            tick()
        }
        updateGestureExclusion()
        animateFrames()
    }

    /** Letters near the screen edge must not trigger the back gesture. */
    private fun updateGestureExclusion() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        systemGestureExclusionRects = if (isOpen) {
            listOf(Rect(0, (geometry.panelTop(mode) * dp).toInt(), width, ((geometry.buttonTop + DockGeometry.BUTTON_HEIGHT) * dp).toInt()))
        } else {
            emptyList()
        }
    }

    private fun select(i: Int, focusAt: Float) {
        val count = sections(mode).size
        if (i != selected) {
            val first = selected < 0
            selected = i
            layoutContent()
            tick()
            if (mode == DockGeometry.CATEGORIES) {
                val x = geometry.tileX(i)
                if (first) {
                    blob.markX.snapTo(x)
                    blob.markY.snapTo(geometry.tileY(i))
                    blob.hold.snapTo(0f)
                }
                blob.markSize.target = 1f
                blob.bulgeX.target = x
                blob.bulge.target = if (i < geometry.categoryColumns) 12f else 0f
            } else if (first) {
                blob.focus.snapTo(focusAt)
            }
        }
        if (mode != DockGeometry.CATEGORIES) {
            blob.focus.target = focusAt
            blob.spread.target = 1f
            blob.bulgeX.target = DockGeometry.SLIDER_MARGIN + focusAt * (geometry.width - 2 * DockGeometry.SLIDER_MARGIN) / count
            blob.bulge.target = 50f
        }
        animateFrames()
    }

    private fun unpick() {
        touch?.locked = false
        selected = -1
        layoutContent()
        blob.dropSize.target = 0f
        blob.bulge.target = 0f
        blob.spread.target = 0f
        blob.markSize.target = 0f
        animateFrames()
    }

    private val warp = Warp()

    private fun pick(x: Float, y: Float, sliding: Boolean) {
        val count = sections(mode).size
        if (count == 0) return
        if (mode == DockGeometry.CATEGORIES) {
            val halfTile = (geometry.width - 24f) / geometry.categoryColumns / 2 + 3f
            val nearest = (0 until count).minBy { maxOf(abs(x - geometry.tileX(it)) / halfTile, abs(y - geometry.tileY(it)) / 39f) }
            if (maxOf(abs(x - geometry.tileX(nearest)) / halfTile, abs(y - geometry.tileY(nearest)) / 39f) < 1f) select(nearest, 0f)
            return
        }
        val at = ((x - DockGeometry.SLIDER_MARGIN) / (geometry.width - 2 * DockGeometry.SLIDER_MARGIN) * count).coerceIn(0.02f, count - 0.02f)
        var i = at.toInt()
        if (!sliding && selected >= 0) {
            // A tap goes to the item that is drawn there, and those near the last choice are spread apart.
            warp.set(count, blob.focus.target, 1.1f * blob.spread.target)
            i = 0
            while (i < count - 1 && at > warp.at(i + 1f)) i++
            select(i, i + 0.5f)
            return
        }
        // Stay with the current item until the finger is clearly over the next one.
        if (sliding && selected in 0 until count && i != selected && (if (i > selected) at - selected - 1 else selected - at) < 0.15f) i = selected
        select(i, if (sliding) at else i + 0.5f)
    }

    private fun setHot(i: Int) {
        if (i == hot) return
        hot = i
        grow.snapTo(0f)
        if (i >= 0) {
            grow.target = 1f
            tick()
        }
        animateFrames()
    }

    private fun cellAt(x: Float, y: Float): Int {
        val inList = if (isOpen) y - scroll else y
        return cells.indexOfFirst { abs(x - it.x) <= it.w / 2 && abs(inList - it.y) <= it.h / 2 && visibility(it) > 0.35f }
    }

    private fun buttonAt(x: Float) = buttons.firstOrNull { x >= it.x - 4f && x <= it.x + it.w + 4f }

    private fun stick() {
        blob.markX.target = geometry.tileX(selected)
        blob.markY.target = geometry.tileY(selected)
        blob.hold.target = 1f
        animateFrames()
    }

    private fun followFinger(x: Float, y: Float) {
        blob.markX.target = x.coerceIn(42f, geometry.width - 42f)
        blob.markY.target = y.coerceIn(geometry.panelTop(mode) + 36f, geometry.panelBottom - 36f)
        blob.hold.target = 0f
        blob.dropSize.target = 0f
        animateFrames()
    }

    /** The category stays put and a drop stretches after the finger. */
    private fun stretchTo(x: Float, y: Float) {
        blob.dropX.target = x
        blob.dropY.target = y
        val away = hypot(x - geometry.tileX(selected), y - geometry.tileY(selected)) > 20f
        blob.dropSize.target = if (away && y > geometry.panelTop(mode) - 4f) 1f else 0f
        animateFrames()
    }

    private fun letGo() {
        if (mode == DockGeometry.CATEGORIES && selected >= 0) {
            blob.dropSize.target = 0f
            stick()
        }
    }

    // endregion
    // region Touch

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x / dp
        val y = event.y / dp
        if (forwarding) {
            forward(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) forwarding = false
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                velocity?.recycle()
                velocity = null
                if (!launcher.isInState(LauncherState.NORMAL) || !onDown(x, y)) return false
                requestUnbufferedDispatch(event)
                // On the home screen, swipes for notifications or the next page still belong to the launcher.
                if (isOpen || touch?.from != From.APP) parent.requestDisallowInterceptTouchEvent(true)
            }

            MotionEvent.ACTION_MOVE -> touch?.let {
                if (!isOpen && it.from == From.APP && hypot(x - it.x, y - it.y) > touchSlop) {
                    cancelTouch()
                    startForwarding(event, it)
                } else {
                    onMove(it, x, y)
                    if (it.scrolling) (velocity ?: VelocityTracker.obtain().also { new -> velocity = new }).addMovement(event)
                }
            }

            MotionEvent.ACTION_UP -> touch?.let {
                if (it.scrolling) velocity?.addMovement(event)
                onUp(it)
            }

            MotionEvent.ACTION_CANCEL -> cancelTouch()
        }
        return true
    }

    private fun startForwarding(event: MotionEvent, from: Touch) {
        forwarding = true
        val down = MotionEvent.obtain(event.downTime, event.downTime, MotionEvent.ACTION_DOWN, from.x * dp, from.y * dp, 0)
        forward(down)
        down.recycle()
        forward(event)
    }

    private fun forward(event: MotionEvent) {
        val workspace = launcher.workspace ?: return
        val copy = MotionEvent.obtain(event)
        copy.offsetLocation((left - workspace.left).toFloat(), (top - workspace.top).toFloat())
        workspace.dispatchTouchEvent(copy)
        copy.recycle()
    }

    private fun cancelTouch() {
        removeCallbacks(settle)
        removeCallbacks(longPress)
        touch ?: return
        touch = null
        setHot(-1)
        letGo()
    }

    private fun onDown(x: Float, y: Float): Boolean {
        touch = null
        if (y >= geometry.googleTop - 5f) {
            touch = Touch(x, y, From.GOOGLE)
            return true
        }
        if (y >= geometry.buttonTop - 5f) {
            val button = buttonAt(x) ?: return false
            touch = Touch(x, y, From.DOCK)
            if (button.mode == HOME) {
                if (!isOpen) launcher.workspace?.moveToDefaultScreen()
            }
            setMode(button.mode)
            return true
        }
        if (!isOpen) {
            val firstPage = (launcher.workspace?.scrollX ?: 0) == 0
            touch = when {
                !firstPage -> return false
                y > lineY - 22f && y < lineY + 12f && abs(x - geometry.width / 2) < 70f -> Touch(x, y, From.LINE)
                cellAt(x, y) >= 0 -> Touch(x, y, From.APP)
                else -> return false
            }
            if (touch?.from == From.APP) pressApp(x, y)
            invalidate()
            return true
        }
        val reach = if (mode != DockGeometry.CATEGORIES && selected >= 0) 0f else 4f
        if (y >= geometry.panelTop(mode) - reach) {
            touch = Touch(x, y, From.PANEL).apply { up = true }
            pick(x, y, sliding = false)
            if (mode == DockGeometry.CATEGORIES && selected >= 0) {
                blob.dropX.snapTo(x)
                blob.dropY.snapTo(y)
                stick()
            }
            return true
        }
        if (fling != 0f) {
            // This touch only stops the list.
            fling = 0f
            touch = Touch(x, y, From.BLANK).apply {
                moved = true
                scrolling = true
                scrollFrom = scroll
            }
        } else if (cellAt(x, y) >= 0) {
            touch = Touch(x, y, From.APP)
            pressApp(x, y)
        } else {
            touch = Touch(x, y, From.BLANK)
        }
        return true
    }

    private fun pressApp(x: Float, y: Float) {
        setHot(cellAt(x, y))
        postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
    }

    /** The finger rested for a moment. On a category that holds it, on a button it switches. */
    private fun onRest(t: Touch) {
        val x = t.stillX
        val y = t.stillY
        if (y >= geometry.buttonTop - 4f) {
            overDock(t, x, y, resting = true)
            return
        }
        if (!isOpen || y < geometry.panelTop(mode) - 6f) return
        t.out = false
        t.set = true
        t.refX = x
        t.refY = y
        setHot(-1)
        pick(x, y, sliding = true)
        if (mode == DockGeometry.CATEGORIES && selected >= 0) {
            t.locked = true
            t.lockX = x
            t.lockY = y
            t.lockUntil = 0
            blob.dropX.snapTo(x)
            blob.dropY.snapTo(y)
            blob.dropSize.target = 0f
            stick()
            tick()
        }
    }

    /** Coming down, moving level or resting on a button switches to it. Passing by on the way up does not. */
    private fun overDock(t: Touch, x: Float, y: Float, resting: Boolean) {
        val button = buttonAt(x) ?: return
        if (y < geometry.buttonTop + 2f) return
        val dx = abs(x - t.refX)
        val dy = y - t.refY
        setHot(-1)
        if (button.mode == mode) {
            if (t.up && y > geometry.buttonTop + 8f) {
                t.up = false
                t.set = false
                t.out = false
                if (selected >= 0) unpick()
            }
            return
        }
        val central = abs(x - button.x - button.w / 2) < button.w * 0.36f
        if (resting || (dy > 3f && dy > dx * 0.5f) || (dx > 6f && central && abs(dy) < dx * 0.12f)) {
            t.up = false
            t.set = false
            t.out = false
            setMode(button.mode)
        }
    }

    private fun onMove(t: Touch, x: Float, y: Float) {
        if (!t.moved && hypot(x - t.x, y - t.y) < 7f) return
        if (!t.moved) removeCallbacks(longPress)
        t.moved = true
        t.nowX = x
        t.nowY = y
        if (isOpen && scrollMax > 0f && (t.from == From.APP || t.from == From.BLANK)) {
            if (!t.scrolling) {
                // Start from here, so that the list doesn't jump by the distance that told a pull from a tap.
                t.scrolling = true
                t.scrollFrom = scroll - (y - t.y)
                setHot(-1)
            }
            scrollTo(t.scrollFrom + y - t.y)
            return
        }
        when (t.from) {
            From.GOOGLE, From.BLANK -> return

            From.LINE -> {
                val rows = ((geometry.homeBottom - 14f - y) / PITCH).roundToInt().coerceIn(0, fittingRows)
                if (rows != min(rowsWanted, fittingRows)) {
                    rowsWanted = rows
                    layoutContent()
                    tick()
                }
                lineY = y.coerceIn(geometry.homeBottom - fittingRows * PITCH - 22f, geometry.homeBottom - 6f)
                invalidate()
                return
            }

            From.APP -> {
                val i = cellAt(x, y)
                setHot(if (i == hot) i else -1)
                return
            }

            From.DOCK, From.PANEL -> Unit
        }
        val dx = x - t.refX
        val rise = t.refY - y
        val distance = hypot(dx, rise)
        if (t.stillX.isNaN() || hypot(x - t.stillX, y - t.stillY) > 3f) {
            t.stillX = x
            t.stillY = y
            removeCallbacks(settle)
            postDelayed(settle, REST_MS)
        }
        if (y >= geometry.buttonTop - 4f) {
            overDock(t, x, y, resting = false)
        } else if (isOpen) {
            t.up = true
            if (mode == DockGeometry.CATEGORIES) moveOverCategories(t, x, y, dx, rise) else moveOverSlider(t, x, y, dx, rise, distance)
            if (scrollMax > 0f && edgeSpeed() != 0f) animateFrames()
        }
        if (distance > 14f) {
            t.refX = x - dx * 14f / distance
            t.refY = y + rise * 14f / distance
        }
    }

    private fun moveOverCategories(t: Touch, x: Float, y: Float, dx: Float, rise: Float) {
        val panelTop = geometry.panelTop(mode)
        if (y < panelTop - 6f) {
            if (selected >= 0) {
                t.locked = false
                letGo()
                setHot(cellAt(x, y))
            }
            return
        }
        setHot(-1)
        if (t.locked && t.lockUntil == 0L && hypot(x - t.lockX, y - t.lockY) > 12f) t.lockUntil = SystemClock.uptimeMillis() + HOLD_MS
        val rising = rise > 2f && rise > abs(dx) * 0.3f
        if (t.locked && abs(x - t.lockX) > 20f && !rising && abs(y - t.lockY) < 24f) t.locked = false
        if (t.locked && (t.lockUntil == 0L || SystemClock.uptimeMillis() < t.lockUntil)) {
            stretchTo(x, y)
            return
        }
        t.locked = false
        // On the way up to the apps, the edges of the neighbours don't count.
        val leaving = selected in 0 until geometry.categoryColumns && rising && y <= panelTop + 35f
        if (!leaving) pick(x, y, sliding = true)
        if (selected >= 0) followFinger(x, y)
    }

    private fun moveOverSlider(t: Touch, x: Float, y: Float, dx: Float, rise: Float, distance: Float) {
        if (y < geometry.panelTop(mode) - 6f) {
            if (selected >= 0) {
                t.out = true
                setHot(cellAt(x, y))
            }
            return
        }
        // Heading up means going to an app, so the choice stays. Moving sideways changes it.
        val rising = rise > 3f && rise > abs(dx) * 0.36f
        val sideways = abs(dx) > 8f && abs(rise) < abs(dx) * 0.25f
        if (t.out) {
            if (!sideways && rise >= -10f) return
            t.out = false
            t.set = true
        }
        setHot(-1)
        if (!rising && distance > 8f) t.set = true
        if (!t.set || !rising) pick(x, y, sliding = true)
        if (selected >= 0 && y <= geometry.panelBottom - 35f) t.set = true
    }

    private fun onUp(t: Touch) {
        removeCallbacks(settle)
        removeCallbacks(longPress)
        touch = null
        letGo()
        when (t.from) {
            From.LINE -> {
                prefs.edit { putInt(KEY_ROWS, rowsWanted) }
                layoutContent()
                return
            }

            From.GOOGLE -> {
                if (!t.moved) openGoogle(t.x)
                return
            }

            From.BLANK -> {
                if (t.scrolling) {
                    startFling()
                } else if (!t.moved) {
                    goHome()
                }
                return
            }

            else -> Unit
        }
        if (t.scrolling) {
            startFling()
            return
        }
        val cell = cells.getOrNull(hot)
        if (cell != null) {
            open(cell)
        } else if (selected >= 0 && mode != DockGeometry.CATEGORIES) {
            blob.focus.target = selected + 0.5f
            blob.bulgeX.target = geometry.itemX(mode, selected, sections(mode).size)
            animateFrames()
        }
    }

    private fun startFling() {
        val tracker = velocity ?: return
        tracker.computeCurrentVelocity(1000)
        fling = (tracker.yVelocity / dp).coerceIn(-MAX_FLING, MAX_FLING)
        tracker.recycle()
        velocity = null
        if (abs(fling) < 60f) fling = 0f
        animateFrames()
    }

    // endregion
    // region Opening

    private fun open(cell: Cell) {
        setHot(-1)
        placeProxy(cell)
        history.record(cell.app)
        // The welcome tip explains the drag, so it can go once an app was found that way.
        if (isOpen) LauncherPrefs.get(launcher).put(OnboardingPrefs.HOME_BOUNCE_SEEN, true)
        ItemClickHandler.INSTANCE.onClick(proxy)
    }

    private fun showMenu() {
        val cell = cells.getOrNull(hot) ?: return
        cancelTouch()
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        placeProxy(cell)
        PopupContainerWithArrow.showForIcon(proxy)
    }

    private fun placeProxy(cell: Cell) {
        val size = (cell.size * dp).roundToInt()
        val left = ((cell.x - cell.size / 2) * dp).roundToInt()
        val top = ((cell.y - cell.h / 2 + if (isOpen) scroll else 0f) * dp).roundToInt()
        proxy.setIconSizePx(size)
        proxy.reset()
        proxy.applyFromApplicationInfo(cell.app)
        proxy.setTextVisibility(false)
        proxy.setPadding(0, 0, 0, 0)
        proxy.layoutParams = (proxy.layoutParams as LayoutParams).apply {
            width = size
            height = size
            leftMargin = left
            topMargin = top
        }
        // The menu and the launch animation need the position now, before the next layout pass.
        proxy.measure(MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY))
        proxy.layout(left, top, left + size, top + size)
    }

    private fun openGoogle(x: Float) {
        val intent = when {
            x > geometry.width - 58f -> LawnQsbLayout.getLensIntent(launcher)
            x > geometry.width - 98f -> LawnQsbLayout.getVoiceIntent(Google, launcher)
            else -> null
        }
        if (intent != null) {
            launcher.startActivity(intent)
        } else {
            launcher.lifecycleScope.launch { Google.launch(launcher) }
        }
    }

    // endregion

    companion object {
        private const val HOME = -1
        private const val COLUMNS = 5
        private const val ICON_SIZE = 56f
        private const val PITCH = 92f
        private const val MIN_LABEL_SCALE = 0.8f

        /** Over what distance rows fade at the ends of the list, and how near to them a drag moves it, how fast. */
        private const val FADE = 40f
        private const val EDGE = 64f
        private const val EDGE_SPEED = 480f
        private const val MAX_FLING = 4000f

        private const val LINE_SPACE = 30f
        private const val HOME_BUTTON_WIDTH = 50f
        private const val BUTTON_COLOR = 0xFF26315C.toInt()
        private const val KEY_ROWS = "rows"

        /** How long the finger has to rest to hold a category, and how long the hold lasts after moving off. */
        private const val REST_MS = 130L
        private const val HOLD_MS = 600L
        private const val LIKELY_FRESH_MS = 60 * 1000L

        private val ASK = intArrayOf(R.string.smart_dock_ask_letter, R.string.smart_dock_ask_color, R.string.smart_dock_ask_category)
        private val WHEEL = intArrayOf(0xFF34A853.toInt(), 0xFFFBBC04.toInt(), 0xFFEA4335.toInt(), 0xFF4285F4.toInt())
    }
}
