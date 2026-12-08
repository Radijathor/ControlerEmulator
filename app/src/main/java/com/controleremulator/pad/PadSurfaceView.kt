package com.controleremulator.pad

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import androidx.core.view.WindowInsetsCompat
import com.controleremulator.hid.PadButton
import com.controleremulator.hid.PadState
import com.controleremulator.layout.AspectFitter
import com.controleremulator.layout.Direction
import com.controleremulator.layout.ElementType
import com.controleremulator.layout.HitShape
import com.controleremulator.layout.PadElement
import com.controleremulator.layout.PadLayout
import com.controleremulator.layout.StickOriginMode
import com.controleremulator.layout.StickSide
import kotlin.math.max
import kotlin.math.min

/**
 * Draws a [PadLayout] and turns touches into a [PadState]. Knows nothing about
 * Bluetooth or any transport: it writes [state] and calls [onStateChanged].
 *
 * Coordinate mapping: the layout's normalised 0..1 space is mapped onto the "safe
 * rect", the view minus system bar / cutout / gesture insets and a small edge
 * guard. Touches that land outside the safe rect never claim an element, so the
 * system back-swipe is not eaten, and a layout adapts to the safe rect's aspect
 * via [AspectFitter].
 *
 * The layout passed in is never mutated; the view works on a fitted deep copy.
 *
 * Touch rules (see the spec's Multi-touch section): pointers are tracked by id, a
 * pointer is claimed by one element on touch-down and keeps it until release,
 * ACTION_CANCEL clears everything, and [releaseAll] must be called by the host on
 * pause and window focus loss.
 *
 * Not thread-safe: main thread only. [onStateChanged] receives the same mutable
 * [state] instance every time; copy it (PadState.copyFrom) if it is kept.
 */
@SuppressLint("ClickableViewAccessibility")
open class PadSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    // ---- public API -------------------------------------------------------

    /** The live controller state this view writes into. */
    val state = PadState()

    /** Called after any change to [state], on the main thread. Never talks to a transport itself. */
    var onStateChanged: ((PadState) -> Unit)? = null

    /** The layout to show. The view keeps its own fitted copy; this object is not mutated. */
    var layout: PadLayout? = null
        set(value) {
            field = value
            onLayoutAssigned()
        }

    /**
     * Stick throw radius as a fraction of the short screen edge. 0.17 is neutral: a
     * stick element's own size (rx/ry) is its throw radius. Other values scale every
     * stick's throw radius proportionally, so pinch-resized sticks keep their
     * relative sizes.
     */
    var stickRadiusFraction: Float = DEFAULT_STICK_RADIUS_FRACTION
        set(value) {
            field = value.coerceIn(0.05f, 0.40f)
            invalidate()
        }

    /** When non-null, replaces every stick's own dead zone (fraction of travel, 0..0.5). */
    var deadzoneOverride: Float? = null

    /** When non-null, replaces every stick's own response curve exponent. */
    var curveOverride: Float? = null

    /** Multiplies every element's opacity. 1 leaves the layout's own values. */
    var opacityScale: Float = 1f
        set(value) {
            field = value.coerceIn(0.2f, 2f)
            invalidate()
        }

    /** Scales every element's drawn and touchable size about its centre. */
    var sizeScale: Float = 1f
        set(value) {
            field = value.coerceIn(0.5f, 2f)
            rebuildGeometry()
            invalidate()
        }

    /** Haptic tick when a button or d-pad direction goes down. */
    var hapticsEnabled: Boolean = true

    /**
     * Release everything: every claimed pointer, every stick, every held button.
     * Call from the activity's onPause and onWindowFocusChanged(false). Also called
     * internally on cancel, detach and focus loss. Emits one state update if
     * anything was held.
     */
    open fun releaseAll() {
        releaseAllInternal()
        refreshState()
        invalidate()
    }

    // ---- geometry shared with the editor ---------------------------------

    /** Layout bounds in pixels: the view minus insets and edge guard. */
    protected val safe = RectF()

    /** The fitted working copy that is drawn and hit tested. */
    protected var working: PadLayout? = null
        private set

    protected var elCount = 0
        private set

    // Per-element pixel geometry, rebuilt by rebuildGeometry(). Sizes include sizeScale.
    protected var gcx = FloatArray(0)
        private set
    protected var gcy = FloatArray(0)
        private set
    protected var grx = FloatArray(0)
        private set
    protected var gry = FloatArray(0)
        private set
    protected var hrx = FloatArray(0)
        private set
    protected var hry = FloatArray(0)
        private set

    protected open val drawHiddenElements: Boolean get() = false
    protected open val effectiveSizeScale: Float get() = sizeScale

    protected val density: Float get() = resources.displayMetrics.density

    // ---- runtime touch state ---------------------------------------------

    /** Owns who holds what; the view only feeds it geometry and applies its answers. */
    private val resolver = TouchResolver()
    private var sticks = arrayOfNulls<StickProcessor>(0)
    private var tapX = FloatArray(0)
    private var tapY = FloatArray(0)
    private var tapTime = LongArray(0)
    private var tapMoved = BooleanArray(0)
    private var labels = arrayOf<String>()

    private var pulseMask = 0
    private val clearPulse = Runnable {
        pulseMask = 0
        refreshState()
        invalidate()
    }
    private val lastState = PadState()

    private var insetL = 0
    private var insetT = 0
    private var insetR = 0
    private var insetB = 0

    // ---- paints and scratch (allocated once, never in onDraw) -------------

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        color = PadPalette.DEFAULT_ACCENT
    }
    private val backgroundPaint = Paint().apply { style = Paint.Style.FILL }

    /** Control colours for the working layout; recomputed by [refreshPalette], never per frame. */
    private var palette = PadPalette.DEFAULT
    private var backgroundColor: Int? = null
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val fontMetrics = Paint.FontMetrics()
    private val tmp = RectF()
    private val crossPath = Path()

    init {
        isFocusable = false
    }

    // ---- layout assignment and fitting -----------------------------------

    /** Hook for subclasses: the [layout] property was assigned. */
    protected open fun onLayoutAssigned() {
        installWorking(null)
        refit()
    }

    /** The layout that [refit] adapts to the current aspect. Editors return their own edited copy. */
    protected open fun fitBase(): PadLayout? = layout

    /** Subclass hook called at the end of every [rebuildGeometry]. */
    protected open fun onGeometryRebuilt() {}

    protected fun refit() {
        if (safe.width() <= 0f || safe.height() <= 0f) {
            installWorking(null)
            return
        }
        val base = fitBase()
        if (base == null) {
            installWorking(null)
            return
        }
        installWorking(AspectFitter.fit(base, safe.width() / safe.height()))
    }

    /** Swap the working copy, dropping any held input, and rebuild geometry. */
    protected fun installWorking(newWorking: PadLayout?) {
        releaseAllInternal()
        working = newWorking
        refreshPalette()
        elCount = -1 // force reallocation of per-element arrays
        rebuildGeometry()
        refreshState()
        invalidate()
    }

    /** Re-derive the palette and background from the working layout's colours. Call after they change. */
    protected fun refreshPalette() {
        val w = working
        palette = PadPalette.from(w?.buttonColor)
        glowPaint.color = palette.accent
        backgroundColor = w?.backgroundColor
        invalidate()
    }

    /**
     * Recompute pixel geometry from the working layout. Cheap; call after mutating
     * element positions or sizes. Keeps held input if the element count is unchanged.
     */
    protected fun rebuildGeometry() {
        val w = working
        val n = w?.elements?.size ?: 0
        if (n != elCount) {
            elCount = n
            gcx = FloatArray(n); gcy = FloatArray(n)
            grx = FloatArray(n); gry = FloatArray(n)
            hrx = FloatArray(n); hry = FloatArray(n)
            resolver.resize(n)
            sticks = arrayOfNulls(n)
            tapX = FloatArray(n); tapY = FloatArray(n)
            tapTime = LongArray(n); tapMoved = BooleanArray(n)
            labels = Array(n) { "" }
        }
        if (w != null) {
            val sx = safe.width()
            val sy = safe.height()
            val s = effectiveSizeScale
            for (i in 0 until n) {
                val e = w.elements[i]
                gcx[i] = safe.left + e.cx * sx
                gcy[i] = safe.top + e.cy * sy
                grx[i] = e.rx * sx * s
                gry[i] = e.ry * sy * s
                val reach = max(e.reach, 0.5f)
                hrx[i] = grx[i] * reach
                hry[i] = gry[i] * reach
                if (e.type == ElementType.STICK && sticks[i] == null) sticks[i] = StickProcessor()
                labels[i] = e.label ?: if (e.type == ElementType.BUTTON) PadButton.nameOf(e.binding) else ""
                feedResolver(i, e)
            }
        }
        onGeometryRebuilt()
    }

    private fun feedResolver(i: Int, e: PadElement) {
        val kind = when (e.type) {
            ElementType.STICK -> TouchResolver.KIND_STICK
            ElementType.DPAD_BUTTON -> TouchResolver.KIND_DPAD
            else -> TouchResolver.KIND_BUTTON
        }
        // Legacy types never reach the runtime after migration; keep them inert if one slips through.
        val live = e.visible && e.type != ElementType.BUTTON_CLUSTER && e.type != ElementType.DPAD_AREA
        val stick = e.type == ElementType.STICK
        val zone = if (stick) e.effectiveZone() else null
        val sx = safe.width()
        val sy = safe.height()
        resolver.set(
            i, kind, e.shape == HitShape.RADIAL, gcx[i], gcy[i], hrx[i], hry[i],
            group = groupId(i), direction = dirBit(e.direction), diagonals = e.diagonals, enabled = live,
            summonable = stick && e.originMode != StickOriginMode.FIXED,
            zoneLeft = if (zone != null) safe.left + zone.left * sx else 0f,
            zoneTop = if (zone != null) safe.top + zone.top * sy else 0f,
            zoneRight = if (zone != null) safe.left + zone.right * sx else 0f,
            zoneBottom = if (zone != null) safe.top + zone.bottom * sy else 0f,
        )
    }

    /** Small int id for element [i]'s group: the index of the first element sharing its group string. */
    private fun groupId(i: Int): Int {
        val g = working?.elements?.get(i)?.group ?: return -1
        val list = working?.elements ?: return -1
        for (j in 0..i) if (list[j].group == g) return j
        return -1
    }

    private fun dirBit(direction: String?): Int = when (direction) {
        Direction.NORTH -> DIR_N
        Direction.SOUTH -> DIR_S
        Direction.EAST -> DIR_E
        Direction.WEST -> DIR_W
        else -> 0
    }

    private fun recomputeSafe() {
        val guard = EDGE_GUARD_DP * density
        safe.set(
            max(insetL.toFloat(), guard),
            insetT.toFloat(),
            width - max(insetR.toFloat(), guard),
            height - insetB.toFloat(),
        )
    }

    // ---- view lifecycle ---------------------------------------------------

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeSafe()
        refit()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val compat = WindowInsetsCompat.toWindowInsetsCompat(insets, this)
        val types = WindowInsetsCompat.Type.systemBars() or
            WindowInsetsCompat.Type.displayCutout() or
            WindowInsetsCompat.Type.systemGestures()
        val i = compat.getInsets(types)
        if (i.left != insetL || i.top != insetT || i.right != insetR || i.bottom != insetB) {
            insetL = i.left
            insetT = i.top
            insetR = i.right
            insetB = i.bottom
            recomputeSafe()
            refit()
        }
        return super.onApplyWindowInsets(insets)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestApplyInsets()
    }

    override fun onDetachedFromWindow() {
        releaseAllInternal()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) releaseAll()
    }

    // ---- touch ------------------------------------------------------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (working == null) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A fresh gesture: anything still claimed is stale (a missed UP/CANCEL).
                releaseAllInternal()
                requestUnbufferedDispatch(event)
                val idx = event.actionIndex
                claim(event.getPointerId(idx), event.getX(idx), event.getY(idx), event.eventTime)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                requestUnbufferedDispatch(event)
                val idx = event.actionIndex
                claim(event.getPointerId(idx), event.getX(idx), event.getY(idx), event.eventTime)
            }
            MotionEvent.ACTION_MOVE -> {
                for (idx in 0 until event.pointerCount) {
                    moveTo(event.getPointerId(idx), event.getX(idx), event.getY(idx))
                }
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                release(event.getPointerId(event.actionIndex), event.eventTime)
            }
            MotionEvent.ACTION_CANCEL -> releaseAllInternal()
        }
        refreshState()
        invalidate()
        return true
    }

    private fun claim(pid: Int, x: Float, y: Float, time: Long) {
        if (x < safe.left || x > safe.right || y < safe.top || y > safe.bottom) return
        val w = working ?: return
        val best = resolver.down(pid, x, y)
        if (best < 0) return
        val e = w.elements[best]
        if (e.type == ElementType.STICK) {
            val p = sticks[best] ?: StickProcessor().also { sticks[best] = it }
            p.mode = e.originMode
            p.radius = throwRadius(best)
            p.deadzone = deadzoneOverride ?: e.deadzone
            p.saturation = e.saturation
            p.curve = curveOverride ?: e.curve
            p.press(x, y, gcx[best], gcy[best])
            tapX[best] = x
            tapY[best] = y
            tapTime[best] = time
            tapMoved[best] = false
        }
    }

    private fun moveTo(pid: Int, x: Float, y: Float) {
        val i = resolver.primaryOf(pid)
        if (i < 0) return
        val e = working?.elements?.get(i) ?: return
        if (e.type == ElementType.STICK) {
            sticks[i]?.move(x, y)
            if (!tapMoved[i]) {
                val slop = TAP_SLOP_DP * density
                val dx = x - tapX[i]
                val dy = y - tapY[i]
                if (dx * dx + dy * dy > slop * slop) tapMoved[i] = true
            }
        } else {
            resolver.move(pid, x, y)
        }
    }

    private fun release(pid: Int, time: Long) {
        val i = resolver.up(pid)
        if (i < 0) return
        val e = working?.elements?.get(i) ?: return
        if (e.type == ElementType.STICK) {
            sticks[i]?.release()
            val bit = e.clickBinding
            // A stick summoned from its zone never clicks: otherwise tapping empty screen would press L3/R3.
            if (bit in 0 until PadButton.COUNT && !resolver.wasSummoned(i) && !tapMoved[i] &&
                time - tapTime[i] <= TAP_MAX_MS
            ) {
                pulseMask = pulseMask or (1 shl bit)
                removeCallbacks(clearPulse)
                postDelayed(clearPulse, PULSE_MS)
            }
        }
    }

    private fun releaseAllInternal() {
        resolver.clear()
        for (s in sticks) s?.release()
        pulseMask = 0
        removeCallbacks(clearPulse)
    }

    /** Smaller is closer to the centre. Negative means a miss. */
    protected fun hitScore(i: Int, x: Float, y: Float): Float = resolver.hitScore(i, x, y)

    protected fun throwRadius(i: Int): Float =
        min(grx[i], gry[i]) * (stickRadiusFraction / DEFAULT_STICK_RADIUS_FRACTION)

    // ---- state ------------------------------------------------------------

    private fun press(bit: Int) {
        if (bit < 0 || bit >= PadButton.COUNT) return
        state.setButton(bit, true)
        // Triggers go out as analog as well; the transport owns the analog/digital toggle.
        if (bit == PadButton.L2) state.l2 = 1f
        if (bit == PadButton.R2) state.r2 = 1f
    }

    /** Rebuild [state] from the held elements, then notify and tick if it changed. */
    private fun refreshState() {
        val w = working
        state.reset()
        if (w != null) {
            var up = false
            var down = false
            var left = false
            var right = false
            for (i in 0 until elCount) {
                if (!resolver.isOwned(i)) continue
                val e = w.elements[i]
                when (e.type) {
                    ElementType.BUTTON -> press(e.binding)
                    ElementType.DPAD_BUTTON -> if (resolver.isPressed(i)) {
                        when (dirBit(e.direction)) {
                            DIR_N -> up = true
                            DIR_S -> down = true
                            DIR_W -> left = true
                            DIR_E -> right = true
                        }
                        press(e.binding)
                    }
                    ElementType.BUTTON_CLUSTER, ElementType.DPAD_AREA -> Unit
                    ElementType.STICK -> {
                        val p = sticks[i]
                        if (p != null && p.active) {
                            if (e.side == StickSide.LEFT) {
                                state.leftX = p.outX
                                state.leftY = p.outY
                            } else {
                                state.rightX = p.outX
                                state.rightY = p.outY
                            }
                        }
                    }
                }
            }
            state.setDpad(up, down, left, right)
        }
        if (pulseMask != 0) {
            for (bit in 0 until PadButton.COUNT) if (pulseMask and (1 shl bit) != 0) press(bit)
        }

        if (!differs(state, lastState)) return
        val newButtons = state.buttons and lastState.buttons.inv()
        val newDpad = (state.dpadUp && !lastState.dpadUp) || (state.dpadDown && !lastState.dpadDown) ||
            (state.dpadLeft && !lastState.dpadLeft) || (state.dpadRight && !lastState.dpadRight)
        lastState.copyFrom(state)
        if (hapticsEnabled && (newButtons != 0 || newDpad)) {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        }
        onStateChanged?.invoke(state)
    }

    private fun differs(a: PadState, b: PadState): Boolean =
        a.leftX != b.leftX || a.leftY != b.leftY || a.rightX != b.rightX || a.rightY != b.rightY ||
            a.l2 != b.l2 || a.r2 != b.r2 || a.digitalDiffers(b)

    // ---- drawing ----------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        drawBackground(canvas)
        drawControls(canvas)
    }

    /** Paints the layout's background colour over the whole view; draws nothing when it is null. */
    protected fun drawBackground(canvas: Canvas) {
        val c = backgroundColor ?: return
        backgroundPaint.color = c
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backgroundPaint)
    }

    protected fun drawControls(canvas: Canvas) {
        val w = working ?: return
        val list = w.elements
        for (i in 0 until elCount) drawElement(canvas, i, list[i])
    }

    private fun drawElement(canvas: Canvas, i: Int, e: PadElement) {
        if (!e.visible && !drawHiddenElements) return
        var a = (e.opacity * opacityScale).coerceIn(MIN_ALPHA, 1f)
        if (!e.visible) a *= 0.4f
        val held = resolver.isOwned(i)
        when (e.type) {
            ElementType.BUTTON -> drawBlob(
                canvas, gcx[i], gcy[i], grx[i], gry[i], e.shape == HitShape.RECT, held, a, labels[i],
            )
            ElementType.DPAD_BUTTON -> drawDpadButton(canvas, i, e, a)
            ElementType.BUTTON_CLUSTER, ElementType.DPAD_AREA -> Unit // migrated away on load
            ElementType.STICK -> drawStick(canvas, i, a, held)
        }
    }

    private fun alpha255(f: Float): Int = (f.coerceIn(0f, 1f) * 255f).toInt()

    private fun drawShape(canvas: Canvas, rect: Boolean, r: RectF, p: Paint) {
        if (rect) {
            val c = min(r.width(), r.height()) * 0.3f
            canvas.drawRoundRect(r, c, c, p)
        } else {
            canvas.drawOval(r, p)
        }
    }

    /**
     * A button-like blob. Pressed state grows the shape and adds a bright halo that
     * extends beyond the artwork, so it is still visible with a finger on top.
     */
    private fun drawBlob(
        canvas: Canvas, cx: Float, cy: Float, rx: Float, ry: Float,
        rect: Boolean, pressed: Boolean, a: Float, label: String,
    ) {
        val base = min(rx, ry)
        val grow = if (pressed) PRESS_GROW else 1f
        val ax = rx * grow
        val ay = ry * grow
        if (pressed) {
            val pad = base * 0.22f
            glowPaint.strokeWidth = base * 0.26f
            glowPaint.alpha = 190
            tmp.set(cx - ax - pad, cy - ay - pad, cx + ax + pad, cy + ay + pad)
            drawShape(canvas, rect, tmp, glowPaint)
        }
        tmp.set(cx - ax, cy - ay, cx + ax, cy + ay)
        fillPaint.color = if (pressed) palette.accent else palette.fill
        fillPaint.alpha = alpha255(if (pressed) max(a, 0.9f) else a)
        drawShape(canvas, rect, tmp, fillPaint)
        strokePaint.color = if (pressed) palette.accentLight else palette.stroke
        strokePaint.alpha = alpha255(min(1f, a + 0.3f))
        strokePaint.strokeWidth = STROKE_DP * density
        drawShape(canvas, rect, tmp, strokePaint)
        drawLabel(canvas, label, cx, cy, ax, base * grow, pressed, a)
    }

    private fun drawLabel(
        canvas: Canvas, label: String, cx: Float, cy: Float, halfWidth: Float, base: Float,
        pressed: Boolean, a: Float,
    ) {
        if (label.isEmpty()) return
        val byHeight = base * 0.95f
        val byWidth = halfWidth * 2f * 0.82f / (label.length * 0.62f)
        textPaint.textSize = min(byHeight, byWidth)
        textPaint.color = if (pressed) palette.labelPressed else palette.label
        textPaint.alpha = alpha255(min(1f, a + 0.4f))
        textPaint.getFontMetrics(fontMetrics)
        canvas.drawText(label, cx, cy - (fontMetrics.ascent + fontMetrics.descent) / 2f, textPaint)
    }

    /** A rounded square with an arrow pointing the arm's way; lit while the thumb presses it. */
    private fun drawDpadButton(canvas: Canvas, i: Int, e: PadElement, a: Float) {
        val pressed = resolver.isPressed(i)
        val cx = gcx[i]
        val cy = gcy[i]
        drawBlob(canvas, cx, cy, grx[i], gry[i], true, pressed, a, "")

        val s = min(grx[i], gry[i]) * (if (pressed) PRESS_GROW else 1f) * ARROW_SIZE
        var ux = 0f
        var uy = 0f
        when (dirBit(e.direction)) {
            DIR_N -> uy = -1f
            DIR_S -> uy = 1f
            DIR_E -> ux = 1f
            DIR_W -> ux = -1f
            else -> return
        }
        // Tip along the direction, base back along it, with the perpendicular as the base's span.
        crossPath.reset()
        crossPath.moveTo(cx + ux * s, cy + uy * s)
        crossPath.lineTo(cx - ux * s * 0.6f - uy * s, cy - uy * s * 0.6f + ux * s)
        crossPath.lineTo(cx - ux * s * 0.6f + uy * s, cy - uy * s * 0.6f - ux * s)
        crossPath.close()
        fillPaint.color = if (pressed) palette.labelPressed else palette.label
        fillPaint.alpha = alpha255(min(1f, a + 0.4f))
        canvas.drawPath(crossPath, fillPaint)
    }

    private fun drawStick(canvas: Canvas, i: Int, a: Float, held: Boolean) {
        val p = sticks[i]
        val active = held && p != null && p.active
        val r = throwRadius(i)
        val bx = if (active) p!!.originX else gcx[i]
        val by = if (active) p!!.originY else gcy[i]
        // The knob is always drawn at the CLAMPED position, never the raw thumb.
        val kx = if (active) p!!.knobX else gcx[i]
        val ky = if (active) p!!.knobY else gcy[i]

        fillPaint.color = palette.fill
        fillPaint.alpha = alpha255(a * if (active) 0.7f else 0.45f)
        canvas.drawCircle(bx, by, r, fillPaint)
        strokePaint.color = palette.stroke
        strokePaint.alpha = alpha255(min(1f, a + 0.3f))
        strokePaint.strokeWidth = STROKE_DP * density
        canvas.drawCircle(bx, by, r, strokePaint)

        val knobR = r * 0.42f * (if (active) PRESS_GROW else 1f)
        if (active) {
            glowPaint.strokeWidth = knobR * 0.35f
            glowPaint.alpha = 190
            canvas.drawCircle(kx, ky, knobR + knobR * 0.25f, glowPaint)
        }
        fillPaint.color = if (active) palette.accent else palette.knob
        fillPaint.alpha = alpha255(if (active) max(a, 0.9f) else min(1f, a + 0.2f))
        canvas.drawCircle(kx, ky, knobR, fillPaint)
        strokePaint.color = if (active) palette.accentLight else palette.stroke
        canvas.drawCircle(kx, ky, knobR, strokePaint)
    }

    companion object {
        const val DEFAULT_STICK_RADIUS_FRACTION = 0.17f

        const val DIR_N = TouchResolver.DIR_N
        const val DIR_S = TouchResolver.DIR_S
        const val DIR_E = TouchResolver.DIR_E
        const val DIR_W = TouchResolver.DIR_W

        private const val EDGE_GUARD_DP = 14f
        private const val TAP_SLOP_DP = 10f
        private const val TAP_MAX_MS = 300L
        private const val PULSE_MS = 60L

        private const val ARROW_SIZE = 0.42f
        private const val PRESS_GROW = 1.14f
        private const val STROKE_DP = 2f
        private const val MIN_ALPHA = 0.08f
    }
}
