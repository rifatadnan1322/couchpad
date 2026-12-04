package com.couchpad.app

import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

/** Xbox inputs. Bits 0..15 are XInput buttons; LT/RT are sent as analog trigger values. */
object Inputs {
    const val UP = 0x1; const val DOWN = 0x2; const val LEFT = 0x4; const val RIGHT = 0x8
    const val START = 0x10; const val BACK = 0x20; const val LS = 0x40; const val RS = 0x80
    const val LB = 0x100; const val RB = 0x200; const val GUIDE = 0x400
    const val A = 0x1000; const val B = 0x2000; const val X = 0x4000; const val Y = 0x8000
    const val LT = 0x10000; const val RT = 0x20000

    val BITS = linkedMapOf(
        "A" to A, "B" to B, "X" to X, "Y" to Y, "LB" to LB, "RB" to RB, "LT" to LT, "RT" to RT,
        "START" to START, "BACK" to BACK, "LS" to LS, "RS" to RS,
        "UP" to UP, "DOWN" to DOWN, "LEFT" to LEFT, "RIGHT" to RIGHT, "GUIDE" to GUIDE,
    )
    /** Text drawn on the button. */
    val KEY_TEXT = mapOf("START" to "☰", "BACK" to "⧉", "LS" to "L3", "RS" to "R3",
        "UP" to "▲", "DOWN" to "▼", "LEFT" to "◀", "RIGHT" to "▶", "GUIDE" to "⊛")
    /** Text on the remap chips in the editor. */
    val CHIP_TEXT = mapOf("START" to "☰ Start", "BACK" to "⧉ Back", "LS" to "L3", "RS" to "R3",
        "UP" to "▲ Up", "DOWN" to "▼ Down", "LEFT" to "◀ Left", "RIGHT" to "▶ Right", "GUIDE" to "⊛ Guide")
    val DEFAULT_COLOR = mapOf("A" to "#3fbf5f", "B" to "#e0473e", "X" to "#3b82f6", "Y" to "#f2b632")
    const val GREY = "#8a93a6"
    val SWATCHES = listOf("#3fbf5f", "#e0473e", "#3b82f6", "#f2b632", "#a06cf0", "#f07ab8", "#3fc7c7", "#8a93a6")
    /** 8-way D-pad, starting at "right" and going clockwise (screen y points down). */
    val DPAD_SECTORS = intArrayOf(RIGHT, RIGHT or DOWN, DOWN, DOWN or LEFT, LEFT, LEFT or UP, UP, UP or RIGHT)
}

val PLAYER_COLORS = intArrayOf(Color.parseColor("#2f80ed"), Color.parseColor("#e5484d"),
    Color.parseColor("#30a46c"), Color.parseColor("#f5a524"))

fun playerColor(player: Int): Int = PLAYER_COLORS[((player - 1).coerceAtLeast(0)) % PLAYER_COLORS.size]

/**
 * One control on the pad. Same fields as the browser version's layouts, so layouts saved on
 * the PC work in both. x/y = centre in % of screen width/height; size = % of screen height.
 */
class Control(
    var id: String = newId(),
    var type: String = "button",          // button | stick | dpad
    var input: String = "A",              // button: which Xbox input
    var label: String = "",
    var x: Float = 50f, var y: Float = 50f,
    var size: Float = 20f,
    var shape: String = "circle",         // circle | pill | square | zone
    var color: String = Inputs.GREY,
    var w: Float = 30f, var h: Float = 40f,   // zone width/height in % of screen
    var side: String = "L",               // stick: L | R | D (acts as D-pad)
    var floating: Boolean = false,        // stick appears where you touch on its half
    var haptic: Boolean = true,           // vibrate on press/release
) {
    fun copy(): Control = fromJson(toJson()).also { it.id = newId() }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("type", type); put("x", x.toDouble()); put("y", y.toDouble()); put("size", size.toDouble())
        when (type) {
            "button" -> {
                put("input", input); put("label", label); put("shape", shape); put("color", color)
                if (shape == "zone") { put("w", w.toDouble()); put("h", h.toDouble()) }
            }
            "stick" -> { put("side", side); put("floating", floating) }
        }
        if (!haptic) put("haptic", false)
    }

    companion object {
        fun newId() = "c" + Random.nextInt(0x1000000, 0x7fffffff).toString(36)

        fun fromJson(o: JSONObject): Control {
            val c = Control()
            c.id = o.optString("id").ifEmpty { newId() }
            c.type = o.optString("type", "button").let { if (it in listOf("button", "stick", "dpad")) it else "button" }
            c.x = o.optDouble("x", 50.0).toFloat().coerceIn(0f, 100f)
            c.y = o.optDouble("y", 50.0).toFloat().coerceIn(0f, 100f)
            c.size = o.optDouble("size", 20.0).toFloat().let { if (it.isNaN()) 20f else it }.coerceIn(5f, 80f)
            c.input = o.optString("input", "A").let { if (Inputs.BITS.containsKey(it)) it else "A" }
            c.label = o.optString("label", "")
            c.shape = o.optString("shape", "circle").let { if (it in listOf("circle", "pill", "square", "zone")) it else "circle" }
            c.color = o.optString("color", "").let { s ->
                if (s.matches(Regex("#[0-9a-fA-F]{6}"))) s else Inputs.DEFAULT_COLOR[c.input] ?: Inputs.GREY
            }
            c.w = o.optDouble("w", 30.0).toFloat().coerceIn(5f, 100f)
            c.h = o.optDouble("h", 40.0).toFloat().coerceIn(5f, 100f)
            c.side = o.optString("side", "L").let { if (it in listOf("L", "R", "D")) it else "L" }
            c.floating = o.optBoolean("floating", false)
            c.haptic = o.optBoolean("haptic", true)
            return c
        }
    }
}

class Layout(var name: String, var theme: String = "default", val controls: MutableList<Control> = mutableListOf()) {
    val party get() = theme == "party"

    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name); put("theme", theme)
        put("controls", JSONArray().apply { controls.forEach { put(it.toJson()) } })
    }

    fun deepCopy(): Layout = fromJson(toJson())

    companion object {
        fun fromJson(o: JSONObject): Layout {
            val arr = o.optJSONArray("controls") ?: JSONArray()
            val list = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(Control::fromJson) }.toMutableList()
            return Layout(o.optString("name", "Layout"), if (o.optString("theme") == "party") "party" else "default", list)
        }
    }
}

/** Built-in layouts (same as the browser version). Ids: "p:<key>". Saved ones on the PC: "c:<name>". */
object Presets {
    private fun b(input: String, label: String, x: Float, y: Float, size: Float, shape: String = "circle", color: String? = null,
                  w: Float = 30f, h: Float = 40f) =
        Control(type = "button", input = input, label = label, x = x, y = y, size = size, shape = shape,
            color = color ?: (Inputs.DEFAULT_COLOR[input] ?: Inputs.GREY), w = w, h = h)

    private fun s(side: String, x: Float, y: Float, size: Float, floating: Boolean) =
        Control(type = "stick", side = side, x = x, y = y, size = size, floating = floating)

    private fun d(x: Float, y: Float, size: Float) = Control(type = "dpad", x = x, y = y, size = size)

    fun all(): LinkedHashMap<String, Layout> = linkedMapOf(
        "p:party" to Layout("Party (AirConsole-style)", "party", mutableListOf(
            s("L", 24f, 58f, 54f, true),
            b("A", "Grab", 84f, 70f, 38f),
            b("X", "Chop", 63f, 62f, 30f),
            b("B", "Dash", 84f, 28f, 24f),
            b("LB", "", 24f, 14f, 14f, "pill"),
            b("START", "", 8f, 12f, 10f, "pill"),
        )),
        "p:partyZones" to Layout("Party zones (giant buttons)", "party", mutableListOf(
            s("L", 25f, 58f, 50f, true),
            b("B", "", 75.5f, 30f, 20f, "zone", w = 47f, h = 38f),
            b("A", "", 75.5f, 75f, 20f, "zone", w = 47f, h = 46f),
            b("START", "", 8f, 12f, 10f, "pill"),
        )),
        "p:overcooked" to Layout("Overcooked 2", "default", mutableListOf(
            s("L", 20f, 62f, 40f, true),
            b("A", "Grab", 86f, 74f, 32f),
            b("X", "Chop", 70f, 64f, 27f),
            b("B", "Dash", 88f, 36f, 22f),
            b("Y", "", 72f, 31f, 16f),
            b("LB", "", 12f, 15f, 14f, "pill", Inputs.GREY),
            b("BACK", "", 38f, 15f, 11f, "pill"),
            b("START", "", 62f, 15f, 11f, "pill"),
        )),
        "p:xbox" to Layout("Full controller", "default", mutableListOf(
            b("LT", "", 7f, 13f, 15f, "pill", Inputs.GREY), b("LB", "", 20f, 13f, 13f, "pill", Inputs.GREY),
            b("RB", "", 80f, 13f, 13f, "pill", Inputs.GREY), b("RT", "", 93f, 13f, 15f, "pill", Inputs.GREY),
            s("L", 16f, 52f, 32f, false), d(33f, 78f, 30f), s("R", 67f, 78f, 30f, false),
            b("A", "", 85f, 70f, 16f), b("B", "", 93f, 50f, 16f), b("X", "", 77f, 50f, 16f), b("Y", "", 85f, 30f, 16f),
            b("BACK", "", 42f, 32f, 10f, "pill"), b("START", "", 58f, 32f, 10f, "pill"),
        )),
        "p:simple" to Layout("Simple (stick + 2 buttons)", "default", mutableListOf(
            s("L", 22f, 60f, 44f, true),
            b("A", "", 84f, 66f, 36f), b("B", "", 64f, 70f, 26f),
            b("START", "", 60f, 15f, 11f, "pill"),
        )),
    )
}
