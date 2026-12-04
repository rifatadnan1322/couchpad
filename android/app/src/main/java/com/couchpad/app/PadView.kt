package com.couchpad.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The touch gamepad: draws the layout, turns fingers into an Xbox state, gives haptic feedback,
 * and (in edit mode) lets you drag and resize controls.
 */
@SuppressLint("ViewConstructor")
class PadView(context: Context, private val prefs: Prefs, private val haptics: () -> Haptics?) : View(context) {

    interface Listener {
        fun onPadState(mask: Int, lx: Float, ly: Float, rx: Float, ry: Float, urgent: Boolean)
        fun onSelectionChanged(c: Control?)
        fun onControlEdited(c: Control)
    }

    var listener: Listener? = null

    var layout: Layout = Presets.all().getValue("p:party")
        set(v) { field = v; selected = null; releaseAll(); invalidate() }

    var player: Int = 0
        set(v) { if (field != v) { field = v; bgShader = null; invalidate() } }

    var editing = false
        set(v) { field = v; releaseAll(); if (!v) selected = null; invalidate() }

    var selected: Control? = null
        private set

    private val dp = resources.displayMetrics.density
    private var W = 1f
    private var H = 1f
    private var unit = 1f

    // ---------------------------------------------------------------- geometry
    private class G { var cx = 0f; var cy = 0f; var w = 0f; var h = 0f }
    private val g = G()

    private fun geom(c: Control, out: G = G()): G {
        val s = c.size / 100f * unit
        var w = s; var h = s
        if (c.type == "button" && c.shape == "pill") { w = s * 1.7f; h = s * 0.72f }
        if (c.type == "button" && c.shape == "zone") { w = c.w / 100f * W; h = c.h / 100f * H }
        out.cx = c.x / 100f * W; out.cy = c.y / 100f * H; out.w = w; out.h = h
        return out
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        W = w.toFloat().coerceAtLeast(1f); H = h.toFloat().coerceAtLeast(1f); unit = min(W, H)
        bgShader = null
        releaseAll()
    }

    // ---------------------------------------------------------------- touch: play
    private class Ptr(val stick: Control?, var mask: Int, var btn: Control?)
    private class StickState(var ox: Float, var oy: Float) {
        var vx = 0f; var vy = 0f; var kx = 0f; var ky = 0f; var atEdge = false
    }

    private val ptrs = HashMap<Int, Ptr>()
    private val sticks = HashMap<String, StickState>()
    private var lastMask = 0

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (editing) return editTouch(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                down(e.getPointerId(i), e.getX(i), e.getY(i))
            }
            MotionEvent.ACTION_MOVE -> for (i in 0 until e.pointerCount) move(e.getPointerId(i), e.getX(i), e.getY(i))
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> up(e.getPointerId(e.actionIndex))
            MotionEvent.ACTION_CANCEL -> releaseAll()
        }
        return true
    }

    private fun down(id: Int, x: Float, y: Float) {
        val b = hitPressable(x, y)
        if (b != null) {
            val m = maskFor(b, x, y)
            ptrs[id] = Ptr(null, m, b)
            if (m != 0 && b.haptic) haptics()?.press()
            update(true)
            return
        }
        val c = hitStick(x, y) ?: return
        val gg = geom(c); val r = gg.w / 2
        val st = if (c.floating) StickState(x.coerceIn(r, max(r, W - r)), y.coerceIn(r, max(r, H - r))) else StickState(gg.cx, gg.cy)
        sticks[c.id] = st
        ptrs[id] = Ptr(c, 0, null)
        stickMove(c, st, x, y)
        update(true)
    }

    private fun move(id: Int, x: Float, y: Float) {
        val p = ptrs[id] ?: return
        if (p.stick == null) {                     // slide between buttons without lifting
            val nb = hitPressable(x, y)
            val nm = if (nb != null) maskFor(nb, x, y) else 0
            if (nm != p.mask) {
                if (nm and p.mask.inv() != 0) { if (nb?.haptic == true) haptics()?.press() }
                else if (nm == 0 && p.btn?.haptic == true) haptics()?.release()
                p.mask = nm; p.btn = nb
                update(true)
            }
        } else {
            val st = sticks[p.stick.id] ?: return
            stickMove(p.stick, st, x, y)
            update(false)
        }
    }

    private fun up(id: Int) {
        val p = ptrs.remove(id) ?: return
        if (p.stick != null) sticks.remove(p.stick.id)
        else if (p.mask != 0 && p.btn?.haptic == true) haptics()?.release()
        update(true)
    }

    /** Lets go of everything (app hidden, screen off, editor opened...). */
    fun releaseAll() {
        ptrs.clear(); sticks.clear()
        update(true)
    }

    private fun hitPressable(x: Float, y: Float): Control? {
        var best: Control? = null
        var bestD = 1.15f                           // 15 % slop around each button
        for (c in layout.controls) {
            if (c.type != "button" && c.type != "dpad") continue
            geom(c, g)
            val dx = (x - g.cx) / (g.w / 2); val dy = (y - g.cy) / (g.h / 2)
            val d = if (c.type == "button" && c.shape == "circle") hypot(dx, dy) else max(abs(dx), abs(dy))
            if (d <= bestD) { best = c; bestD = d }
        }
        return best
    }

    private fun maskFor(c: Control, x: Float, y: Float): Int {
        if (c.type == "button") return Inputs.BITS[c.input] ?: 0
        geom(c, g)
        val dx = x - g.cx; val dy = y - g.cy
        if (hypot(dx, dy) < g.w * 0.09f) return 0
        return Inputs.DPAD_SECTORS[Math.floorMod((atan2(dy, dx) / (Math.PI / 4)).roundToInt(), 8)]
    }

    private fun hitStick(x: Float, y: Float): Control? {
        for (c in layout.controls) {                // fixed sticks: on or near the stick
            if (c.type != "stick" || c.floating || sticks.containsKey(c.id)) continue
            geom(c, g)
            if (hypot(x - g.cx, y - g.cy) <= g.w / 2 * 1.35f) return c
        }
        for (c in layout.controls) {                // floating sticks: anywhere on their half
            if (c.type != "stick" || !c.floating || sticks.containsKey(c.id)) continue
            val leftHalf = c.side != "R" && c.x < 50f || c.side == "L"
            if (if (leftHalf) x < W / 2 else x >= W / 2) return c
        }
        return null
    }

    private fun stickMove(c: Control, st: StickState, x: Float, y: Float) {
        val r = geom(c, g).w / 2
        var dx = x - st.ox; var dy = y - st.oy
        var dist = hypot(dx, dy)
        if (c.floating && prefs.follow && dist > r) {     // drag the base along with the thumb
            val k = (dist - r) / dist
            st.ox += dx * k; st.oy += dy * k
            dx = x - st.ox; dy = y - st.oy; dist = r
        }
        val norm = min(dist / r, 1f)
        val ux = if (dist > 0) dx / dist else 0f
        val uy = if (dist > 0) dy / dist else 0f
        val dz = prefs.deadZone
        val ft = max(prefs.fullTilt, dz + 0.05f)
        val m = ((norm - dz) / (ft - dz)).coerceIn(0f, 1f)
        st.vx = ux * m; st.vy = uy * m
        st.kx = ux * norm * r; st.ky = uy * norm * r
        if (m >= 0.999f && !st.atEdge) { st.atEdge = true; haptics()?.bump() }
        else if (m < 0.8f) st.atEdge = false
    }

    private fun update(urgent: Boolean) {
        var mask = 0
        for (p in ptrs.values) mask = mask or p.mask
        var lx = 0f; var ly = 0f; var rx = 0f; var ry = 0f
        for (c in layout.controls) {
            if (c.type != "stick") continue
            val st = sticks[c.id] ?: continue
            when (c.side) {
                "D" -> if (hypot(st.vx, st.vy) > 0.45f) {
                    mask = mask or Inputs.DPAD_SECTORS[Math.floorMod((atan2(st.vy, st.vx) / (Math.PI / 4)).roundToInt(), 8)]
                }
                "R" -> { rx += st.vx; ry -= st.vy }          // screen y is down; Xbox y is up
                else -> { lx += st.vx; ly -= st.vy }
            }
        }
        val changed = mask != lastMask
        lastMask = mask
        listener?.onPadState(mask, lx.coerceIn(-1f, 1f), ly.coerceIn(-1f, 1f), rx.coerceIn(-1f, 1f), ry.coerceIn(-1f, 1f), urgent || changed)
        invalidate()
    }

    // ---------------------------------------------------------------- touch: edit
    private class Drag(val c: Control, val resize: Boolean, val sx: Float, val sy: Float,
                       val ox: Float, val oy: Float, val osize: Float, val ow: Float, val oh: Float, val d0: Float)
    private var drag: Drag? = null

    private fun editTouch(e: MotionEvent): Boolean {
        val x = e.x; val y = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val sel = selected
                if (sel != null) {
                    geom(sel, g)
                    if (hypot(x - (g.cx + g.w / 2), y - (g.cy + g.h / 2)) <= 26 * dp) {
                        drag = Drag(sel, true, x, y, sel.x, sel.y, sel.size, sel.w, sel.h,
                            max(10f, hypot(x - g.cx, y - g.cy)))
                        return true
                    }
                }
                val hit = layout.controls.lastOrNull { c ->
                    geom(c, g)
                    abs(x - g.cx) <= g.w / 2 + 6 * dp && abs(y - g.cy) <= g.h / 2 + 6 * dp
                }
                select(hit)
                if (hit != null) drag = Drag(hit, false, x, y, hit.x, hit.y, hit.size, hit.w, hit.h, 1f)
            }
            MotionEvent.ACTION_MOVE -> {
                val d = drag ?: return true
                val c = d.c
                if (!d.resize) {
                    c.x = (((d.ox + (x - d.sx) / W * 100f).coerceIn(0f, 100f)) * 2).roundToInt() / 2f
                    c.y = (((d.oy + (y - d.sy) / H * 100f).coerceIn(0f, 100f)) * 2).roundToInt() / 2f
                } else if (c.type == "button" && c.shape == "zone") {
                    c.w = (d.ow + 2 * (x - d.sx) / W * 100f).roundToInt().toFloat().coerceIn(5f, 100f)
                    c.h = (d.oh + 2 * (y - d.sy) / H * 100f).roundToInt().toFloat().coerceIn(5f, 100f)
                } else {
                    geom(c, g)
                    c.size = (d.osize * hypot(x - g.cx, y - g.cy) / d.d0).roundToInt().toFloat().coerceIn(6f, 75f)
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                drag?.let { listener?.onControlEdited(it.c) }
                drag = null
            }
        }
        return true
    }

    fun select(c: Control?) {
        if (selected !== c) { selected = c; listener?.onSelectionChanged(c) }
        invalidate()
    }

    // ---------------------------------------------------------------- drawing
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2 * resources.displayMetrics.density
        pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f); color = 0x88FFFFFF.toInt()
    }
    private val grid = Paint().apply { color = 0x14FFFFFF; strokeWidth = 1f }
    private val accent = Color.parseColor("#4F8CFF")
    private var bgShader: Shader? = null
    private val rect = RectF()

    private fun ensureBg() {
        if (bgShader != null) return
        bgShader = if (layout.party) {
            val pc = playerColor(player.coerceAtLeast(1))
            RadialGradient(W / 2, H * 1.15f, max(W, H), blend(pc, Color.BLACK, 0.45f), pc, Shader.TileMode.CLAMP)
        } else {
            RadialGradient(W / 2, H * 0.6f, max(W, H) * 0.7f, Color.parseColor("#181c26"), Color.parseColor("#101217"), Shader.TileMode.CLAMP)
        }
    }

    fun refreshTheme() { bgShader = null; invalidate() }

    override fun onDraw(canvas: Canvas) {
        ensureBg()
        fill.shader = bgShader; fill.alpha = 255
        canvas.drawRect(0f, 0f, W, H, fill)
        fill.shader = null

        if (editing) {
            for (i in 1 until 20) canvas.drawLine(W * i / 20f, 0f, W * i / 20f, H, grid)
            for (i in 1 until 10) canvas.drawLine(0f, H * i / 10f, W, H * i / 10f, grid)
        }
        val op = if (editing) 1f else prefs.opacity
        for (c in layout.controls) {
            when (c.type) {
                "button" -> drawButton(canvas, c, op)
                "stick" -> drawStick(canvas, c, op)
                "dpad" -> drawDpad(canvas, c, op)
            }
        }
        if (editing) drawEditOverlay(canvas)
    }

    private fun drawButton(cv: Canvas, c: Control, op: Float) {
        geom(c, g)
        val on = lastMask and (Inputs.BITS[c.input] ?: 0) != 0
        val party = layout.party
        val base = if (party) Color.WHITE else Color.parseColor(c.color)
        cv.save()
        if (on) cv.scale(0.93f, 0.93f, g.cx, g.cy)
        rect.set(g.cx - g.w / 2, g.cy - g.h / 2, g.cx + g.w / 2, g.cy + g.h / 2)
        val rad = when (c.shape) {
            "circle" -> min(g.w, g.h) / 2
            "pill" -> g.h / 2
            "zone" -> 22 * dp
            else -> min(g.w, g.h) * 0.18f
        }
        if (party && !on) {                                     // soft drop shadow
            fill.color = withAlpha(Color.BLACK, 0.2f * op)
            rect.offset(0f, 6 * dp); cv.drawRoundRect(rect, rad, rad, fill); rect.offset(0f, -6 * dp)
        }
        fill.color = withAlpha(base, (if (on) 1f else if (party) 0.18f else 0.28f) * op)
        cv.drawRoundRect(rect, rad, rad, fill)
        stroke.color = withAlpha(base, 0.95f * op)
        stroke.strokeWidth = (if (party) 4 else 3) * dp
        cv.drawRoundRect(rect, rad, rad, stroke)

        val key = Inputs.KEY_TEXT[c.input] ?: c.input
        var fs = min(g.w, g.h) * 0.4f
        if (c.shape == "zone") fs = min(fs, 64 * dp)
        text.color = withAlpha(if (on && party) playerColor(player.coerceAtLeast(1)) else Color.WHITE, op.coerceAtLeast(0.6f))
        text.textSize = fs
        if (c.label.isNotEmpty()) {
            cv.drawText(key, g.cx, g.cy + fs * 0.2f, text)
            text.textSize = fs * 0.36f
            cv.drawText(c.label, g.cx, g.cy + fs * 0.62f, text)
        } else {
            cv.drawText(key, g.cx, g.cy + fs * 0.36f, text)
        }
        cv.restore()
    }

    private fun drawStick(cv: Canvas, c: Control, op: Float) {
        geom(c, g)
        val st = sticks[c.id]
        val bx = st?.ox ?: g.cx; val by = st?.oy ?: g.cy
        val r = g.w / 2
        val a = if (c.floating && st == null && !editing) op * 0.45f else op
        val party = layout.party
        fill.color = withAlpha(Color.WHITE, (if (party) 0.15f else 0.06f) * a)
        cv.drawCircle(bx, by, r, fill)
        stroke.color = withAlpha(Color.WHITE, (if (party) 0.8f else 0.17f) * a)
        stroke.strokeWidth = (if (party) 4 else 2) * dp
        cv.drawCircle(bx, by, r, stroke)
        val kx = bx + (st?.kx ?: 0f); val ky = by + (st?.ky ?: 0f)
        fill.color = withAlpha(Color.BLACK, 0.3f * a)
        cv.drawCircle(kx, ky + 4 * dp, r * 0.46f, fill)
        fill.color = withAlpha(if (st != null || party) Color.WHITE else Color.parseColor("#e9ecf3"), a.coerceAtLeast(0.5f))
        cv.drawCircle(kx, ky, r * 0.46f, fill)
        if (c.side == "D" || c.side == "R") {
            text.color = withAlpha(if (party) Color.WHITE else Color.parseColor("#9aa2b4"), a)
            text.textSize = 12 * dp
            cv.drawText(if (c.side == "D") "D-pad" else "R stick", bx, by + r + 16 * dp, text)
        }
    }

    private fun drawDpad(cv: Canvas, c: Control, op: Float) {
        geom(c, g)
        val l = g.cx - g.w / 2; val t = g.cy - g.h / 2; val w = g.w; val h = g.h
        val arms = arrayOf(
            floatArrayOf(l + w * .33f, t, l + w * .67f, t + h * .36f) to Inputs.UP,
            floatArrayOf(l + w * .33f, t + h * .64f, l + w * .67f, t + h) to Inputs.DOWN,
            floatArrayOf(l, t + h * .33f, l + w * .36f, t + h * .67f) to Inputs.LEFT,
            floatArrayOf(l + w * .64f, t + h * .33f, l + w, t + h * .67f) to Inputs.RIGHT,
        )
        val arrows = arrayOf("▲", "▼", "◀", "▶")
        arms.forEachIndexed { i, (r, bit) ->
            val on = lastMask and bit != 0
            rect.set(r[0], r[1], r[2], r[3])
            fill.color = withAlpha(Color.WHITE, (if (on) 0.75f else if (layout.party) 0.18f else 0.08f) * op)
            cv.drawRoundRect(rect, 6 * dp, 6 * dp, fill)
            stroke.color = withAlpha(Color.WHITE, (if (layout.party) 0.95f else 0.22f) * op); stroke.strokeWidth = 2 * dp
            cv.drawRoundRect(rect, 6 * dp, 6 * dp, stroke)
            text.textSize = w * 0.14f
            text.color = withAlpha(if (on) Color.BLACK else Color.WHITE, op * 0.85f)
            cv.drawText(arrows[i], rect.centerX(), rect.centerY() + w * 0.05f, text)
        }
    }

    private fun drawEditOverlay(cv: Canvas) {
        for (c in layout.controls) {
            geom(c, g)
            rect.set(g.cx - g.w / 2 - 4 * dp, g.cy - g.h / 2 - 4 * dp, g.cx + g.w / 2 + 4 * dp, g.cy + g.h / 2 + 4 * dp)
            if (c === selected) {
                stroke.color = accent; stroke.strokeWidth = 3 * dp
                cv.drawRoundRect(rect, 10 * dp, 10 * dp, stroke)
                val hx = g.cx + g.w / 2; val hy = g.cy + g.h / 2
                fill.color = accent; cv.drawCircle(hx, hy, 15 * dp, fill)
                stroke.color = Color.WHITE; stroke.strokeWidth = 3 * dp; cv.drawCircle(hx, hy, 15 * dp, stroke)
            } else {
                cv.drawRoundRect(rect, 10 * dp, 10 * dp, dash)
            }
        }
    }

    private fun withAlpha(color: Int, a: Float): Int = (color and 0x00FFFFFF) or ((a.coerceIn(0f, 1f) * 255).toInt() shl 24)

    private fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) * (1 - t) + Color.red(b) * t).toInt(),
        (Color.green(a) * (1 - t) + Color.green(b) * t).toInt(),
        (Color.blue(a) * (1 - t) + Color.blue(b) * t).toInt())
}
