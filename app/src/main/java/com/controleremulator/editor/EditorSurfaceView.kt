package com.controleremulator.editor

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import com.controleremulator.R
import com.controleremulator.editor.EditOps.Corner
import com.controleremulator.layout.AspectFitter
import com.controleremulator.layout.Direction
import com.controleremulator.layout.ElementType
import com.controleremulator.layout.HitShape
import com.controleremulator.layout.LayoutPresets
import com.controleremulator.layout.PadElement
import com.controleremulator.layout.PadLayout
import com.controleremulator.layout.StickOriginMode
import com.controleremulator.layout.StickSide
import com.controleremulator.layout.Zone
import com.controleremulator.pad.PadSurfaceView
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Edit mode for a layout. Reuses [PadSurfaceView]'s fitting, geometry and artwork,
 * and replaces all touch handling. It never writes to [state] and never calls
 * onStateChanged, so nothing reaches a transport while editing.
 *
 * Gestures: drag an element to move it, pinch (two fingers, with an element
 * selected) to resize about its centre, tap to select, tap empty space to
 * deselect. With "whole group" on, drag and pinch act on every member of the
 * selected element's group. A selected stick shows four handles on its summon
 * zone; dragging one resizes the zone. Everything else (size, opacity, ...) is
 * edited through the panel in the activity, which calls the functions below.
 *
 * The edited layout is a fitted working copy whose `designedAspect` is the current
 * viewport aspect, so what is on screen is exactly what gets saved. Read it with
 * [editedLayout]. The `layout` property is never mutated.
 *
 * Drawn: every stick's zone under the artwork; on top, every element's HIT area
 * (dashed amber), the selection's artwork bounds and hit area highlighted, a grid
 * when [snapToGrid] is on, and a centre guide line.
 */
class EditorSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : PadSurfaceView(context, attrs) {

    // ---- public API -------------------------------------------------------

    /** The selection changed (null = nothing selected), or whole-group mode flipped. Also fired after undo/redo. */
    var onSelectionChanged: ((PadElement?) -> Unit)? = null

    /** The layout changed and should be autosaved. Fired once per gesture or edit, never per frame. */
    var onLayoutChanged: ((PadLayout) -> Unit)? = null

    /** Undo/redo availability may have changed; re-query [canUndo]/[canRedo]. */
    var onHistoryChanged: (() -> Unit)? = null

    var snapToGrid: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var gridSizeDp: Float = 24f
        set(value) {
            field = value.coerceIn(8f, 96f)
            rebuildGeometry()
            invalidate()
        }

    /** The layout being edited (fitted working copy), or null before the view has a size or layout. */
    val editedLayout: PadLayout? get() = working

    var selectedId: String? = null
        private set

    val selectedElement: PadElement? get() = selectedId?.let { working?.findById(it) }

    /** Whole-group mode: the selection is every member of the selected element's group. */
    var groupMode: Boolean = false
        private set

    /** True when [groupMode] is on and the selected element actually belongs to a group. */
    val groupActive: Boolean get() = groupMode && selectedElement?.group != null

    /** The selected element, or all members of its group in group mode. */
    val selectedElements: List<PadElement>
        get() {
            val el = selectedElement ?: return emptyList()
            val g = el.group
            val w = working
            return if (groupMode && g != null && w != null) w.groupMembers(g) else listOf(el)
        }

    val canUndo: Boolean get() = history.canUndo
    val canRedo: Boolean get() = history.canRedo

    fun selectElement(id: String?) {
        if (id == selectedId) return
        selectedId = id
        // A mode left on would regroup the next unrelated tap.
        if (id == null) groupMode = false
        onSelectionChanged?.invoke(selectedElement)
        invalidate()
    }

    fun setGroupMode(on: Boolean) {
        if (groupMode == on) return
        groupMode = on
        onSelectionChanged?.invoke(selectedElement)
        invalidate()
    }

    /** Vertical centre of the selection as a fraction of the view height, for docking the panel. Null if nothing is selected. */
    fun selectionCentreFraction(): Float? {
        val w = working ?: return null
        val ids = selectedElements.map { it.id }
        if (ids.isEmpty() || height <= 0) return null
        var sum = 0f
        var n = 0
        for (i in 0 until elCount) {
            if (w.elements[i].id in ids) {
                sum += gcy[i]
                n++
            }
        }
        return if (n == 0) null else sum / n / height
    }

    /** Horizontal counterpart of [selectionCentreFraction]. */
    fun selectionCentreFractionX(): Float? {
        val w = working ?: return null
        val ids = selectedElements.map { it.id }
        if (ids.isEmpty() || width <= 0) return null
        var sum = 0f
        var n = 0
        for (i in 0 until elCount) {
            if (w.elements[i].id in ids) {
                sum += gcx[i]
                n++
            }
        }
        return if (n == 0) null else sum / n / width
    }

    /**
     * The size that counts as 100% for [el]: its twin in the layout's preset (fitted to the
     * current aspect so the two are comparable), else its size when the editor opened.
     */
    fun sizeReference(el: PadElement): PadElement? {
        val w = working ?: return null
        val preset = if (LayoutPresets.isPreset(w.id)) LayoutPresets.byId(w.id) else null
        val twin = preset?.let { AspectFitter.fit(it, w.designedAspect).findById(el.id) }
        return twin ?: openedSizes[el.id]
    }

    /**
     * Mutate the layout as one undoable, autosaved edit. Use this for discrete panel actions:
     * `editor.applyEdit { it.findById(id)?.reach = 1.6f }`.
     */
    fun applyEdit(block: (PadLayout) -> Unit) {
        val w = working ?: return
        history.push(w)
        block(w)
        rebuildGeometry()
        invalidate()
        onLayoutChanged?.invoke(w)
        onHistoryChanged?.invoke()
    }

    /**
     * Like [applyEdit], but [block] may refuse by returning false, in which case nothing changes
     * and no undo step is recorded. [block] must not write anything when it refuses.
     */
    private fun tryEdit(block: (PadLayout) -> Boolean): Boolean {
        val w = working ?: return false
        val before = w.deepCopy()
        if (!block(w)) return false
        history.push(before)
        rebuildGeometry()
        invalidate()
        onLayoutChanged?.invoke(w)
        onHistoryChanged?.invoke()
        return true
    }

    // Slider edits: the undo snapshot is taken on the first actual change, so one drag is one
    // step and a tap that changes nothing records none. Saving waits for the end of the drag.
    private var sliderSnapshot = false
    private var sliderEdited = false

    fun beginSliderEdit() {
        sliderSnapshot = false
        sliderEdited = false
    }

    /** Live preview of a slider value on the current selection; not saved until [endSliderEdit]. */
    fun previewEdit(block: (List<PadElement>) -> Unit) {
        val w = working ?: return
        if (!sliderSnapshot) {
            history.push(w)
            sliderSnapshot = true
            onHistoryChanged?.invoke()
        }
        block(selectedElements)
        sliderEdited = true
        rebuildGeometry()
        invalidate()
    }

    fun endSliderEdit() {
        val w = working
        if (sliderEdited && w != null) onLayoutChanged?.invoke(w)
        sliderSnapshot = false
        sliderEdited = false
    }

    /** Sets the selected single element to [percent] of its reference size. No-op in group mode. */
    fun previewSizePercent(percent: Float) {
        val el = selectedElement ?: return
        if (groupActive) return
        val ref = sizeReference(el) ?: return
        previewEdit { EditOps.setSizePercent(it[0], ref.ry, percent) }
    }

    /** One − / + step: [factor] on a single element, or on the whole group about its centre. False if refused. */
    fun stepSize(factor: Float): Boolean {
        val els = selectedElements
        if (els.isEmpty()) return false
        val group = groupActive
        return tryEdit {
            if (group) {
                EditOps.stepScaleGroup(els, factor)
            } else {
                val e = els[0]
                val before = e.ry
                EditOps.stepScale(e, factor)
                e.ry != before
            }
        }
    }

    fun toggleVisible() {
        val target = !(selectedElement?.visible ?: return)
        applyEdit { for (e in selectedElements) e.visible = target }
    }

    /** One d-pad: the flag has to match on every arm. */
    fun setDiagonals(on: Boolean) {
        val g = selectedElement?.group
        applyEdit { l ->
            val arms = if (g != null) l.groupMembers(g) else selectedElements
            for (arm in arms) arm.diagonals = on
        }
    }

    fun resetZone() {
        if (selectedElement?.type != ElementType.STICK) return
        applyEdit { for (e in selectedElements) e.zone = null }
    }

    /** The selected stick on or off: [PadElement.visible] is what the pad and touch resolver already honour. */
    fun setStickOn(on: Boolean) {
        val id = selectedElement?.takeIf { it.type == ElementType.STICK }?.id ?: return
        applyEdit { it.findById(id)?.visible = on }
    }

    /** Sets the selected stick's origin mode (FIXED = stick only, FLOATING / FOLLOWING = zone). */
    fun setStickMode(mode: StickOriginMode) {
        val id = selectedElement?.takeIf { it.type == ElementType.STICK }?.id ?: return
        applyEdit { it.findById(id)?.originMode = mode }
    }

    /** Zones are only editable (and drawn) for a stick that is on and summons from a zone. */
    private fun hasEditableZone(e: PadElement): Boolean =
        e.type == ElementType.STICK && e.visible && e.originMode != StickOriginMode.FIXED

    /**
     * Swap in a whole layout as one undoable step: what "Reset to default" uses.
     * Assigning [layout] instead would clear the history, which made a reset
     * the one edit that could not be taken back.
     */
    fun replaceUndoable(replacement: PadLayout) {
        val w = working ?: return
        if (safe.width() <= 0f || safe.height() <= 0f) return
        history.push(w)
        // Fitted to this screen the same way an assigned layout is.
        adopt(AspectFitter.fit(replacement, safe.width() / safe.height()))
    }

    /**
     * Live preview of the colour dialog: changes what is drawn and nothing else. No undo entry,
     * no save. [applyColours] commits; calling this again with the old values cancels.
     */
    fun previewColours(background: Int?, buttons: Int?) {
        val w = working ?: return
        w.backgroundColor = background
        w.buttonColor = buttons
        refreshPalette()
    }

    /**
     * Commit the colour dialog as one undoable, autosaved step. [beforeBackground] and
     * [beforeButtons] are the colours from before the dialog opened (the preview has already
     * changed the working copy), so the pushed history entry is the layout as it was then.
     */
    fun applyColours(beforeBackground: Int?, beforeButtons: Int?, background: Int?, buttons: Int?) {
        val w = working ?: return
        if (beforeBackground == background && beforeButtons == buttons) {
            previewColours(background, buttons)
            return
        }
        val before = w.deepCopy()
        before.backgroundColor = beforeBackground
        before.buttonColor = beforeButtons
        history.push(before)
        previewColours(background, buttons)
        onLayoutChanged?.invoke(w)
        onHistoryChanged?.invoke()
    }

    fun undo(): Boolean {
        val w = working ?: return false
        val prev = history.undo(w) ?: return false
        adopt(prev)
        return true
    }

    fun redo(): Boolean {
        val w = working ?: return false
        val next = history.redo(w) ?: return false
        adopt(next)
        return true
    }

    /**
     * Mirror every element across the vertical centre line (`cx -> 1 - cx`). Only
     * positions (and stick zones, d-pad arm directions) change: bindings, stick sides
     * and labels are kept, so Start stays Start. Use it to build a left-handed arrangement.
     */
    fun mirror() = applyEdit { l ->
        for (e in l.elements) {
            e.cx = 1f - e.cx
            // Zones are not aspect-fitted, so a plain flip is exact. Written non-null so it survives the stick's side default.
            if (e.type == ElementType.STICK) {
                val z = e.effectiveZone()
                e.zone = Zone(1f - z.right, z.top, 1f - z.left, z.bottom)
            }
            // The arm that lands on the left must still press left.
            if (e.type == ElementType.DPAD_BUTTON) {
                e.direction = when (e.direction) {
                    Direction.EAST -> Direction.WEST
                    Direction.WEST -> Direction.EAST
                    else -> e.direction
                }
            }
        }
    }

    /**
     * Nudge the selection by [stepsX]/[stepsY] steps (positive = right/down); the whole group in
     * group mode. A step is 0.5% of the width or height, or one grid cell when snapping.
     * Rapid nudges of the same element coalesce into a single undo entry.
     */
    fun nudgeSelected(stepsX: Int, stepsY: Int) {
        val w = working ?: return
        val el = selectedElement ?: return
        val sx = safe.width()
        val sy = safe.height()
        if (sx <= 0f || sy <= 0f) return
        val stepX = if (snapToGrid) gridPx() / sx else NUDGE_STEP
        val stepY = if (snapToGrid) gridPx() / sy else NUDGE_STEP
        val now = System.currentTimeMillis()
        if (el.id != lastNudgeId || now - lastNudgeTime > NUDGE_COALESCE_MS) {
            history.push(w)
            onHistoryChanged?.invoke()
        }
        lastNudgeId = el.id
        lastNudgeTime = now
        val els = selectedElements
        val dx = EditOps.clampShift(els.map { it.cx }, stepsX * stepX)
        val dy = EditOps.clampShift(els.map { it.cy }, stepsY * stepY)
        for (e in els) {
            e.cx += dx
            e.cy += dy
        }
        rebuildGeometry()
        invalidate()
        onLayoutChanged?.invoke(w)
    }

    override fun releaseAll() {
        finishGesture(allowDeselect = false)
        super.releaseAll()
    }

    // ---- base hooks -------------------------------------------------------

    /** Hidden elements stay drawn (the base view dims them), so they can be selected and shown again. */
    override val drawHiddenElements: Boolean get() = true

    /** The editor edits normalised sizes directly, so the global size scale must not apply. */
    override val effectiveSizeScale: Float get() = 1f

    override fun onLayoutAssigned() {
        history.clear()
        selectedId = null
        groupMode = false
        openedSizes = emptyMap()
        openedCaptured = false
        resetGesture()
        super.onLayoutAssigned()
        onHistoryChanged?.invoke()
    }

    /** After the first fit the edited copy is the source of truth, so resizes refit it, not the original. */
    override fun fitBase(): PadLayout? = working ?: layout

    override fun onGeometryRebuilt() {
        val w = working
        if (w != null && !openedCaptured) {
            // The fallback 100% for layouts that are not presets.
            openedSizes = w.elements.associate { it.id to it.copy() }
            openedCaptured = true
        }
        val step = max(gridSizeDp * density, 8f)
        val sw = safe.width()
        val sh = safe.height()
        val nv = if (sw > 0f) (sw / step).toInt() + 1 else 0
        val nh = if (sh > 0f) (sh / step).toInt() + 1 else 0
        val need = (nv + nh) * 4
        if (gridLines.size != need) gridLines = FloatArray(need)
        var k = 0
        for (c in 0 until nv) {
            val x = safe.left + c * step
            gridLines[k++] = x; gridLines[k++] = safe.top; gridLines[k++] = x; gridLines[k++] = safe.bottom
        }
        for (r in 0 until nh) {
            val y = safe.top + r * step
            gridLines[k++] = safe.left; gridLines[k++] = y; gridLines[k++] = safe.right; gridLines[k++] = y
        }
    }

    // ---- state ------------------------------------------------------------

    private val history = UndoStack()
    private var gridLines = FloatArray(0)
    private var lastNudgeId: String? = null
    private var lastNudgeTime = 0L
    private var openedSizes: Map<String, PadElement> = emptyMap()
    private var openedCaptured = false

    private var activePid = -1
    private var pinchPid = -1
    private var pinching = false
    private var downX = 0f
    private var downY = 0f
    private var startCx = 0f
    private var startCy = 0f
    private var startRx = 0f
    private var startRy = 0f
    private var pinchDist0 = 0f
    private var snapshotPushed = false
    private var gestureEdited = false
    private var moved = false
    private var downOnEmpty = false

    // What the current drag/pinch acts on, with its state when the gesture (or the surviving finger) began.
    private var dragTargets: List<PadElement> = emptyList()
    private var dragStarts: List<PadElement> = emptyList()

    // Zone handle drag.
    private var zoneCorner: Corner? = null
    private var zoneGrabDx = 0f
    private var zoneGrabDy = 0f
    private var zoneStart = Zone(0f, 0f, 1f, 1f)
    // Zone body drag: moves the whole zone of the selected stick.
    private var zoneMoving = false

    private val rect = RectF()
    private val dash = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    private val gridPaint = Paint().apply {
        style = Paint.Style.STROKE
        color = COLOR_GRID
    }
    private val guidePaint = Paint().apply {
        style = Paint.Style.STROKE
        color = COLOR_GUIDE
        pathEffect = dash
    }
    private val hitFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_HIT_FILL
    }
    private val hitStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = COLOR_HIT
        pathEffect = dash
    }
    private val selStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = COLOR_SELECTED
    }
    private val zoneFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val zoneStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val zoneTextPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_HANDLE_FILL
    }
    private val zoneLabelLeft by lazy { context.getString(R.string.editor_zone_label_left) }
    private val zoneLabelRight by lazy { context.getString(R.string.editor_zone_label_right) }

    // ---- drawing ----------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        val w = working ?: return
        val d = density
        drawBackground(canvas)
        drawZones(canvas, w, d)
        drawControls(canvas)
        gridPaint.strokeWidth = 1f
        hitStrokePaint.strokeWidth = 1.5f * d
        guidePaint.strokeWidth = 1f * d
        selStrokePaint.strokeWidth = 2.5f * d

        if (snapToGrid && gridLines.isNotEmpty()) canvas.drawLines(gridLines, gridPaint)

        val mid = (safe.left + safe.right) / 2f
        canvas.drawLine(mid, safe.top, mid, safe.bottom, guidePaint)
        canvas.drawRect(safe, guidePaint)

        val list = w.elements
        val selGroup = if (groupMode) selectedElement?.group else null
        for (i in 0 until elCount) {
            val e = list[i]
            val selected = e.id == selectedId || (selGroup != null && e.group == selGroup)
            // Hit area: what the finger actually has to land on.
            rect.set(gcx[i] - hrx[i], gcy[i] - hry[i], gcx[i] + hrx[i], gcy[i] + hry[i])
            drawShape(canvas, e.shape == HitShape.RECT, rect, hitFillPaint)
            drawShape(canvas, e.shape == HitShape.RECT, rect, if (selected) selStrokePaint else hitStrokePaint)
            if (selected) {
                // Artwork bounds, so the gap to the hit area is obvious.
                rect.set(gcx[i] - grx[i], gcy[i] - gry[i], gcx[i] + grx[i], gcy[i] + gry[i])
                canvas.drawRect(rect, selStrokePaint)
                val c = 6f * d
                canvas.drawLine(gcx[i] - c, gcy[i], gcx[i] + c, gcy[i], selStrokePaint)
                canvas.drawLine(gcx[i], gcy[i] - c, gcx[i], gcy[i] + c, selStrokePaint)
            }
        }
        drawZoneHandles(canvas, d)
    }

    /** The zone of every stick that is on and in a zone mode, faint and under the controls. Zones map onto the safe rect, as the runtime does. */
    private fun drawZones(canvas: Canvas, w: PadLayout, d: Float) {
        zoneTextPaint.textSize = 11f * d
        for (e in w.elements) {
            if (!hasEditableZone(e)) continue
            val z = e.effectiveZone()
            val base = if (e.side == StickSide.LEFT) COLOR_ZONE_LEFT else COLOR_ZONE_RIGHT
            zoneRect(z)
            zoneFillPaint.color = base
            zoneFillPaint.alpha = 0x1C
            canvas.drawRect(rect, zoneFillPaint)
            zoneStrokePaint.color = base
            zoneStrokePaint.alpha = 0xB0
            zoneStrokePaint.strokeWidth = 1f * d
            zoneStrokePaint.pathEffect = null
            canvas.drawRect(rect, zoneStrokePaint)
            zoneTextPaint.color = base
            zoneTextPaint.alpha = 0xD0
            val label = if (e.side == StickSide.LEFT) zoneLabelLeft else zoneLabelRight
            // Bottom-left: the top edge is where the toolbar sits, and it hid the label there.
            canvas.drawText(label, rect.left + 6f * d, rect.bottom - 6f * d, zoneTextPaint)
        }
    }

    private fun drawZoneHandles(canvas: Canvas, d: Float) {
        val el = selectedElement ?: return
        if (!hasEditableZone(el)) return
        val z = el.effectiveZone()
        selStrokePaint.strokeWidth = 2f * d
        for (c in Corner.entries) {
            canvas.drawCircle(cornerX(z, c), cornerY(z, c), HANDLE_DRAW_DP * d, handleFillPaint)
            canvas.drawCircle(cornerX(z, c), cornerY(z, c), HANDLE_DRAW_DP * d, selStrokePaint)
        }
    }

    private fun zoneRect(z: Zone) {
        val sx = safe.width()
        val sy = safe.height()
        rect.set(safe.left + z.left * sx, safe.top + z.top * sy, safe.left + z.right * sx, safe.top + z.bottom * sy)
    }

    private fun cornerX(z: Zone, c: Corner): Float =
        safe.left + (if (c == Corner.TOP_LEFT || c == Corner.BOTTOM_LEFT) z.left else z.right) * safe.width()

    private fun cornerY(z: Zone, c: Corner): Float =
        safe.top + (if (c == Corner.TOP_LEFT || c == Corner.TOP_RIGHT) z.top else z.bottom) * safe.height()

    private fun drawShape(canvas: Canvas, isRect: Boolean, r: RectF, p: Paint) {
        if (isRect) {
            val c = min(r.width(), r.height()) * 0.2f
            canvas.drawRoundRect(r, c, c, p)
        } else {
            canvas.drawOval(r, p)
        }
    }

    // ---- touch ------------------------------------------------------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = working ?: return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                resetGesture()
                val idx = event.actionIndex
                activePid = event.getPointerId(idx)
                downX = event.getX(idx)
                downY = event.getY(idx)
                // Handles first: they sit on top of whatever control is underneath.
                val corner = pickHandle(downX, downY)
                if (corner != null) {
                    val z = selectedElement!!.effectiveZone()
                    zoneCorner = corner
                    zoneStart = z.copy()
                    zoneGrabDx = cornerX(z, corner) - downX
                    zoneGrabDy = cornerY(z, corner) - downY
                    return true
                }
                val hit = pickElement(downX, downY)
                if (hit >= 0) {
                    val el = w.elements[hit]
                    selectElement(el.id)
                    captureStart(el)
                } else {
                    downOnEmpty = true
                    // Empty space inside the selected stick's zone: a drag from here moves the zone, a tap still deselects.
                    val sel = selectedElement
                    val sx = safe.width()
                    val sy = safe.height()
                    if (sel != null && hasEditableZone(sel) && sx > 0f && sy > 0f &&
                        sel.effectiveZone().contains((downX - safe.left) / sx, (downY - safe.top) / sy)
                    ) {
                        zoneMoving = true
                        zoneStart = sel.effectiveZone().copy()
                    }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val el = selectedElement
                if (el != null && zoneCorner == null && !zoneMoving && !pinching && activePid != -1) {
                    val aIdx = event.findPointerIndex(activePid)
                    val nIdx = event.actionIndex
                    if (aIdx >= 0 && aIdx != nIdx) {
                        val d = hypot(event.getX(aIdx) - event.getX(nIdx), event.getY(aIdx) - event.getY(nIdx))
                        if (d > 1f) {
                            pinchPid = event.getPointerId(nIdx)
                            pinchDist0 = d
                            captureStart(el)
                            pinching = true
                            moved = true // never a tap once two fingers are down
                        }
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> if (pinching) updatePinch(event) else updateDrag(event)
            MotionEvent.ACTION_POINTER_UP -> {
                val pid = event.getPointerId(event.actionIndex)
                if (pinching && (pid == activePid || pid == pinchPid)) {
                    val remaining = if (pid == activePid) pinchPid else activePid
                    val rIdx = event.findPointerIndex(remaining)
                    pinching = false
                    pinchPid = -1
                    activePid = remaining
                    val el = selectedElement
                    if (rIdx >= 0 && el != null) {
                        // Continue dragging with the surviving finger without a jump.
                        downX = event.getX(rIdx)
                        downY = event.getY(rIdx)
                        captureStart(el)
                    } else {
                        activePid = -1
                    }
                } else if (pid == activePid) {
                    activePid = -1
                }
            }
            MotionEvent.ACTION_UP -> finishGesture(allowDeselect = true)
            MotionEvent.ACTION_CANCEL -> finishGesture(allowDeselect = false)
        }
        return true
    }

    private fun updateDrag(event: MotionEvent) {
        if (activePid == -1) return
        val idx = event.findPointerIndex(activePid)
        if (idx < 0) return
        val x = event.getX(idx)
        val y = event.getY(idx)
        if (!moved) {
            val slop = ViewConfiguration.get(context).scaledTouchSlop
            if (hypot(x - downX, y - downY) < slop) return
            moved = true
        }
        val sx = safe.width()
        val sy = safe.height()
        if (sx <= 0f || sy <= 0f) return
        if (zoneMoving) {
            updateZoneMove(x, y, sx, sy)
            return
        }
        if (downOnEmpty) return
        if (zoneCorner != null) {
            updateZoneDrag(x, y, sx, sy)
            return
        }
        val el = selectedElement ?: return
        ensureSnapshot()
        var nx = startCx + (x - downX) / sx
        var ny = startCy + (y - downY) / sy
        if (snapToGrid) {
            nx = snap(nx, gridPx() / sx)
            ny = snap(ny, gridPx() / sy)
        }
        if (dragTargets.size > 1) {
            // One common delta keeps the group's shape; the grabbed element is the one that snaps.
            val dx = EditOps.clampShift(dragStarts.map { it.cx }, nx - startCx)
            val dy = EditOps.clampShift(dragStarts.map { it.cy }, ny - startCy)
            for ((i, t) in dragTargets.withIndex()) {
                t.cx = dragStarts[i].cx + dx
                t.cy = dragStarts[i].cy + dy
            }
        } else {
            el.cx = nx.coerceIn(0f, 1f)
            el.cy = ny.coerceIn(0f, 1f)
        }
        gestureEdited = true
        rebuildGeometry()
        invalidate()
    }

    private fun updateZoneDrag(x: Float, y: Float, sx: Float, sy: Float) {
        val corner = zoneCorner ?: return
        val el = selectedElement ?: return
        ensureSnapshot()
        var nx = (x + zoneGrabDx - safe.left) / sx
        var ny = (y + zoneGrabDy - safe.top) / sy
        if (snapToGrid) {
            nx = snap(nx, gridPx() / sx)
            ny = snap(ny, gridPx() / sy)
        }
        el.zone = EditOps.resizeZone(zoneStart, corner, nx, ny)
        gestureEdited = true
        invalidate()
    }

    private fun updateZoneMove(x: Float, y: Float, sx: Float, sy: Float) {
        val el = selectedElement ?: return
        ensureSnapshot()
        var nl = zoneStart.left + (x - downX) / sx
        var nt = zoneStart.top + (y - downY) / sy
        // Snap the top-left, so the zone lands on the grid and keeps its size.
        if (snapToGrid) {
            nl = snap(nl, gridPx() / sx)
            nt = snap(nt, gridPx() / sy)
        }
        el.zone = EditOps.moveZone(zoneStart, nl - zoneStart.left, nt - zoneStart.top)
        gestureEdited = true
        invalidate()
    }

    private fun updatePinch(event: MotionEvent) {
        val a = event.findPointerIndex(activePid)
        val b = event.findPointerIndex(pinchPid)
        val el = selectedElement
        if (a < 0 || b < 0 || el == null) return
        val dist = hypot(event.getX(a) - event.getX(b), event.getY(a) - event.getY(b))
        if (dragTargets.size > 1) {
            // Refused steps simply leave the group at its last valid size.
            ensureSnapshot()
            val factor = (dist / pinchDist0).coerceIn(PINCH_MIN_FACTOR, PINCH_MAX_FACTOR)
            if (EditOps.scaleGroupFrom(dragStarts, dragTargets, factor)) {
                gestureEdited = true
                rebuildGeometry()
                invalidate()
            }
            return
        }
        val sx = safe.width()
        val sy = safe.height()
        val basePx = min(startRx * sx, startRy * sy)
        if (basePx <= 0f) return
        val minPx = MIN_RADIUS_DP * density
        val maxPx = safe.height() * MAX_RADIUS_OF_HEIGHT
        val scale = (basePx * dist / pinchDist0).coerceIn(minPx, maxPx) / basePx
        ensureSnapshot()
        EditOps.scaleFrom(dragStarts[0], el, scale)
        gestureEdited = true
        rebuildGeometry()
        invalidate()
    }

    private fun finishGesture(allowDeselect: Boolean) {
        if (allowDeselect && downOnEmpty && !moved) selectElement(null)
        val w = working
        if (gestureEdited && w != null) {
            onLayoutChanged?.invoke(w)
            onHistoryChanged?.invoke()
        }
        resetGesture()
    }

    private fun resetGesture() {
        activePid = -1
        pinchPid = -1
        pinching = false
        snapshotPushed = false
        gestureEdited = false
        moved = false
        downOnEmpty = false
        zoneCorner = null
        zoneMoving = false
        dragTargets = emptyList()
        dragStarts = emptyList()
        lastNudgeId = null
    }

    private fun captureStart(el: PadElement) {
        startCx = el.cx
        startCy = el.cy
        startRx = el.rx
        startRy = el.ry
        dragTargets = selectedElements
        dragStarts = dragTargets.map { it.copy() }
    }

    private fun ensureSnapshot() {
        val w = working ?: return
        if (!snapshotPushed) {
            history.push(w)
            snapshotPushed = true
            onHistoryChanged?.invoke()
        }
    }

    /** The corner handle of the selected stick's zone under the point, nearest first. Targets are 48dp. */
    private fun pickHandle(x: Float, y: Float): Corner? {
        val el = selectedElement ?: return null
        if (!hasEditableZone(el)) return null
        val z = el.effectiveZone()
        val reach = HANDLE_TOUCH_DP * density
        var best: Corner? = null
        var bestD = Float.MAX_VALUE
        for (c in Corner.entries) {
            val dist = hypot(cornerX(z, c) - x, cornerY(z, c) - y)
            if (dist <= reach && dist < bestD) {
                bestD = dist
                best = c
            }
        }
        return best
    }

    /** The element whose hit area contains the point and whose centre is nearest; hidden ones included. */
    private fun pickElement(x: Float, y: Float): Int {
        var best = -1
        var bestScore = Float.MAX_VALUE
        for (i in 0 until elCount) {
            val s = hitScore(i, x, y)
            if (s >= 0f && s < bestScore) {
                bestScore = s
                best = i
            }
        }
        return best
    }

    private fun adopt(l: PadLayout) {
        installWorking(l)
        val id = selectedId
        if (id != null && l.findById(id) == null) {
            selectedId = null
            groupMode = false
        }
        onSelectionChanged?.invoke(selectedElement)
        onLayoutChanged?.invoke(l)
        onHistoryChanged?.invoke()
    }

    private fun gridPx(): Float = max(gridSizeDp * density, 8f)

    private fun snap(v: Float, step: Float): Float = if (step <= 0f) v else (v / step).roundToInt() * step

    companion object {
        private const val NUDGE_STEP = 0.005f
        private const val NUDGE_COALESCE_MS = 600L
        private const val MIN_RADIUS_DP = 14f
        private const val MAX_RADIUS_OF_HEIGHT = 0.5f
        private const val PINCH_MIN_FACTOR = 0.2f
        private const val PINCH_MAX_FACTOR = 5f

        private const val HANDLE_DRAW_DP = 8f
        private const val HANDLE_TOUCH_DP = 24f // radius: a 48dp target

        private const val COLOR_GRID = 0x30FFFFFF
        private const val COLOR_GUIDE = 0x70FFFFFF
        private const val COLOR_HIT = 0xFFFFB300.toInt()
        private const val COLOR_HIT_FILL = 0x14FFB300
        private const val COLOR_SELECTED = 0xFF4FC3F7.toInt()
        private const val COLOR_HANDLE_FILL = 0xFF0B1620.toInt()
        private const val COLOR_ZONE_LEFT = 0xFF4FC3F7.toInt()
        private const val COLOR_ZONE_RIGHT = 0xFFBA68C8.toInt()
    }
}
