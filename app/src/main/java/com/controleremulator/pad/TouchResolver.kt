package com.controleremulator.pad

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Decides which element each finger owns, and which d-pad arms it presses.
 * Pure: no View or Android types, so the rules are unit-testable. The view feeds
 * it pixel geometry with [set] and applies the results.
 *
 * Everything on the touch path works on preallocated arrays; nothing allocates.
 *
 * Ownership is kept here because one finger may own several elements (every arm
 * of a d-pad), and release has to free all of them together.
 */
class TouchResolver {

    private var n = 0
    private var kind = IntArray(0)
    private var round = BooleanArray(0)
    private var cx = FloatArray(0)
    private var cy = FloatArray(0)
    private var hrx = FloatArray(0)
    private var hry = FloatArray(0)
    private var group = IntArray(0)
    private var dir = IntArray(0)
    private var diagonals = BooleanArray(0)
    private var enabled = BooleanArray(0)
    private var summonable = BooleanArray(0)
    private var zl = FloatArray(0)
    private var zt = FloatArray(0)
    private var zr = FloatArray(0)
    private var zb = FloatArray(0)

    private var owner = IntArray(0)
    private var pressed = BooleanArray(0)
    private var summoned = BooleanArray(0)
    private var grpX = 0f
    private var grpY = 0f
    private var grpSpan = 0f
    private val primary = IntArray(MAX_POINTERS) { -1 }

    /** Sets the element count. Changing it drops all ownership; the same count keeps it. */
    fun resize(count: Int) {
        if (count == n) return
        n = count
        kind = IntArray(n); round = BooleanArray(n)
        cx = FloatArray(n); cy = FloatArray(n); hrx = FloatArray(n); hry = FloatArray(n)
        group = IntArray(n) { -1 }; dir = IntArray(n); diagonals = BooleanArray(n)
        enabled = BooleanArray(n); summonable = BooleanArray(n)
        zl = FloatArray(n); zt = FloatArray(n); zr = FloatArray(n); zb = FloatArray(n)
        owner = IntArray(n) { -1 }; pressed = BooleanArray(n); summoned = BooleanArray(n)
        primary.fill(-1)
    }

    /**
     * Describe element [i]. [hitRx]/[hitRy] are the hit half-extents (drawn size
     * times reach), [round] selects the radial rather than rectangular hit shape.
     * [group] is a small int id, or -1. [summonable] is for FLOATING/FOLLOWING
     * sticks, which a touch anywhere in the zone rect may summon. Ownership is
     * untouched, so this is safe to call whenever geometry changes.
     */
    fun set(
        i: Int, kind: Int, round: Boolean, cx: Float, cy: Float, hitRx: Float, hitRy: Float,
        group: Int = -1, direction: Int = 0, diagonals: Boolean = true, enabled: Boolean = true,
        summonable: Boolean = false, zoneLeft: Float = 0f, zoneTop: Float = 0f,
        zoneRight: Float = 0f, zoneBottom: Float = 0f,
    ) {
        this.kind[i] = kind; this.round[i] = round
        this.cx[i] = cx; this.cy[i] = cy; hrx[i] = hitRx; hry[i] = hitRy
        this.group[i] = group; dir[i] = direction; this.diagonals[i] = diagonals
        this.enabled[i] = enabled; this.summonable[i] = summonable
        zl[i] = zoneLeft; zt[i] = zoneTop; zr[i] = zoneRight; zb[i] = zoneBottom
    }

    fun isOwned(i: Int): Boolean = owner[i] != -1

    /** True for a d-pad arm the finger currently presses. */
    fun isPressed(i: Int): Boolean = pressed[i]

    /** The element a pointer started on (a d-pad arm stands for its whole group), or -1. */
    fun primaryOf(pid: Int): Int = if (pid in 0 until MAX_POINTERS) primary[pid] else -1

    /**
     * True if the stick was summoned from its zone rather than touched on its own
     * circle. Valid from the claim until the next claim of that element, so it can
     * be read after [up]. A summoned stick must not click: tapping empty screen
     * would otherwise press L3/R3.
     */
    fun wasSummoned(i: Int): Boolean = summoned[i]

    /** Smaller is closer to the centre of the hit area. Negative means a miss. */
    fun hitScore(i: Int, x: Float, y: Float): Float {
        val dx = abs(x - cx[i]) / max(hrx[i], 1f)
        val dy = abs(y - cy[i]) / max(hry[i], 1f)
        return if (!round[i]) {
            val m = max(dx, dy)
            if (m <= 1f) m * m else -1f
        } else {
            val s = dx * dx + dy * dy
            if (s <= 1f) s else -1f
        }
    }

    /** A new finger. Returns the element it claimed, or -1 if it landed on nothing. */
    fun down(pid: Int, x: Float, y: Float): Int {
        if (pid < 0 || pid >= MAX_POINTERS || primary[pid] != -1) return -1

        // 1. Buttons and d-pad arms. A d-pad group already held has all its arms owned, so it is skipped.
        var best = -1
        var bestScore = Float.MAX_VALUE
        for (i in 0 until n) {
            if (!enabled[i] || owner[i] != -1 || kind[i] == KIND_STICK) continue
            val s = hitScore(i, x, y)
            if (s >= 0f && s < bestScore) {
                bestScore = s
                best = i
            }
        }
        if (best >= 0) {
            if (kind[best] == KIND_DPAD) {
                for (j in 0 until n) if (isMember(j, best)) owner[j] = pid
                computeArms(best, x, y)
            } else {
                owner[best] = pid
            }
            summoned[best] = false
            primary[pid] = best
            return best
        }

        // 1b. The middle of a d-pad sits between its arms, outside every arm's hit area, but it is part
        // of the pad: a thumb landing there owns the d-pad and presses nothing until it moves.
        var bestCentre = Float.MAX_VALUE
        for (i in 0 until n) {
            if (!enabled[i] || owner[i] != -1 || kind[i] != KIND_DPAD || !measureGroup(i)) continue
            val dx = abs(x - grpX)
            val dy = abs(y - grpY)
            val m = max(dx, dy)
            if (m <= CENTRE_CLAIM * grpSpan && m < bestCentre) {
                bestCentre = m
                best = i
            }
        }
        if (best >= 0) {
            for (j in 0 until n) if (isMember(j, best)) owner[j] = pid
            computeArms(best, x, y)
            summoned[best] = false
            primary[pid] = best
            return best
        }

        // 2. A stick's own circle.
        bestScore = Float.MAX_VALUE
        for (i in 0 until n) {
            if (!enabled[i] || owner[i] != -1 || kind[i] != KIND_STICK) continue
            val s = hitScore(i, x, y)
            if (s >= 0f && s < bestScore) {
                bestScore = s
                best = i
            }
        }
        if (best >= 0) return claimStick(pid, best, false)

        // 3. Zones: the stick whose home is nearest. FIXED sticks are never summonable.
        var bestDist = Float.MAX_VALUE
        for (i in 0 until n) {
            if (!enabled[i] || owner[i] != -1 || kind[i] != KIND_STICK || !summonable[i]) continue
            if (x < zl[i] || x > zr[i] || y < zt[i] || y > zb[i]) continue
            val dx = x - cx[i]
            val dy = y - cy[i]
            val d = dx * dx + dy * dy
            if (d < bestDist) {
                bestDist = d
                best = i
            }
        }
        return if (best >= 0) claimStick(pid, best, true) else -1
    }

    fun move(pid: Int, x: Float, y: Float) {
        val p = primaryOf(pid)
        if (p < 0) return
        when (kind[p]) {
            KIND_DPAD -> computeArms(p, x, y)
            KIND_BUTTON -> {
                if (hitScore(p, x, y) >= 0f) return
                // Slide: only onto another free plain button, never onto arms or sticks.
                var best = -1
                var bestScore = Float.MAX_VALUE
                for (j in 0 until n) {
                    if (j == p || !enabled[j] || owner[j] != -1 || kind[j] != KIND_BUTTON) continue
                    val s = hitScore(j, x, y)
                    if (s >= 0f && s < bestScore) {
                        bestScore = s
                        best = j
                    }
                }
                if (best >= 0) {
                    owner[p] = -1
                    owner[best] = pid
                    summoned[best] = false
                    primary[pid] = best
                }
            }
            else -> Unit
        }
    }

    /** The finger lifted. Frees everything it owned and returns its primary element, or -1. */
    fun up(pid: Int): Int {
        val p = primaryOf(pid)
        if (p < 0) return -1
        primary[pid] = -1
        for (i in 0 until n) {
            if (owner[i] == pid) {
                owner[i] = -1
                pressed[i] = false
            }
        }
        return p
    }

    fun clear() {
        primary.fill(-1)
        for (i in 0 until n) {
            owner[i] = -1
            pressed[i] = false
        }
    }

    private fun claimStick(pid: Int, i: Int, fromZone: Boolean): Int {
        owner[i] = pid
        summoned[i] = fromZone
        primary[pid] = i
        return i
    }

    /** Fills [grpX], [grpY], [grpSpan] for the d-pad containing [arm]: mean of member centres, farthest member. */
    private fun measureGroup(arm: Int): Boolean {
        var count = 0
        var mx = 0f
        var my = 0f
        for (j in 0 until n) {
            if (!isMember(j, arm)) continue
            count++
            mx += cx[j]
            my += cy[j]
        }
        if (count == 0) return false
        mx /= count
        my /= count
        var span2 = 0f
        for (j in 0 until n) {
            if (!isMember(j, arm)) continue
            val dx = cx[j] - mx
            val dy = cy[j] - my
            span2 = max(span2, dx * dx + dy * dy)
        }
        grpX = mx
        grpY = my
        grpSpan = sqrt(span2)
        return true
    }

    private fun isMember(j: Int, of: Int): Boolean =
        j == of || (group[of] >= 0 && group[j] == group[of] && kind[j] == KIND_DPAD)

    /**
     * Recompute which arms of the d-pad containing [arm] the point presses.
     * Dead spot at the centre, then the best-scoring arm, falling back to the
     * nearest direction so a thumb drifting off the cross keeps its press, plus
     * at most one perpendicular arm for a diagonal.
     */
    private fun computeArms(arm: Int, x: Float, y: Float) {
        for (j in 0 until n) if (isMember(j, arm)) pressed[j] = false
        if (!measureGroup(arm)) return
        val mx = grpX
        val my = grpY
        val dead = DEAD_FRACTION * grpSpan
        val px = x - mx
        val py = y - my
        if (px * px + py * py < dead * dead) return

        var first = -1
        var firstScore = Float.MAX_VALUE
        for (j in 0 until n) {
            if (!isMember(j, arm) || !enabled[j]) continue
            val s = hitScore(j, x, y)
            if (s >= 0f && s < firstScore) {
                firstScore = s
                first = j
            }
        }
        if (first < 0) {
            // Off the cross: the arm pointing the way the thumb went.
            var bestDot = -Float.MAX_VALUE
            for (j in 0 until n) {
                if (!isMember(j, arm) || !enabled[j]) continue
                val ax = cx[j] - mx
                val ay = cy[j] - my
                val len = sqrt(ax * ax + ay * ay)
                if (len <= 0f) continue
                val dot = (ax * px + ay * py) / len
                if (dot > bestDot) {
                    bestDot = dot
                    first = j
                }
            }
        }
        if (first < 0) return
        pressed[first] = true

        if (!diagonals[first]) return
        var second = -1
        var secondScore = Float.MAX_VALUE
        for (j in 0 until n) {
            if (j == first || !isMember(j, arm) || !enabled[j]) continue
            if (isVertical(dir[j]) == isVertical(dir[first])) continue
            val s = hitScore(j, x, y)
            if (s >= 0f && s < secondScore) {
                secondScore = s
                second = j
            }
        }
        if (second >= 0) pressed[second] = true
    }

    private fun isVertical(d: Int): Boolean = d and (DIR_N or DIR_S) != 0

    companion object {
        const val KIND_BUTTON = 0
        const val KIND_DPAD = 1
        const val KIND_STICK = 2

        const val DIR_N = 1
        const val DIR_S = 2
        const val DIR_E = 4
        const val DIR_W = 8

        /** The no-press dead spot, as a fraction of the d-pad's half-span. */
        const val DEAD_FRACTION = 0.15f

        /** Half-size of the square around a d-pad's centre that still claims it, as a fraction of its span. */
        const val CENTRE_CLAIM = 0.5f

        private const val MAX_POINTERS = 32
    }
}
