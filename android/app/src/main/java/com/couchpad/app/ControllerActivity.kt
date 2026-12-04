package com.couchpad.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import org.json.JSONObject

/**
 * The controller screen. The connection itself lives in [CouchPadService]; this screen only draws
 * the pad and sends what your fingers do. Leaving it (home, screen off, switching apps) never
 * disconnects - only the Disconnect button does. The back button is locked while playing.
 */
class ControllerActivity : Activity(), CouchPadService.Listener, PadView.Listener {

    private lateinit var prefs: Prefs
    private lateinit var pad: PadView
    private lateinit var hud: LinearLayout
    private lateinit var dot: View
    private lateinit var playerText: TextView
    private lateinit var msText: TextView
    private lateinit var banner: TextView
    private lateinit var flash: TextView
    private lateinit var menu: ScrollView
    private lateinit var editBar: HorizontalScrollView
    private lateinit var inspector: ScrollView
    private lateinit var layoutName: EditText
    private lateinit var styleBtn: Button
    private lateinit var batteryWarn: TextView

    private val main = Handler(Looper.getMainLooper())
    private val layouts = LinkedHashMap<String, Layout>()
    private var currentId = "p:party"
    private var attached: CouchPadService? = null
    private var shownPlayer = 0
    private var lastBackToast = 0L
    private var started = false

    private val service get() = CouchPadService.instance
    private val origin get() = service?.status?.origin?.ifEmpty { null } ?: prefs.activeOrigin

    // ---------------------------------------------------------------- lifecycle
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (service == null) {
            if (prefs.activeOrigin.isEmpty()) { goConnect(null); return }
            CouchPadService.start(this, prefs.activeOrigin)        // resume a session never ended
        }
        loadLayouts()
        buildUi()
        applyLayout(prefs.layoutId)
        lockBackButton()
    }

    override fun onStart() {
        super.onStart()
        started = true
        tryAttach()
        fetchLayouts()
    }

    override fun onStop() {
        started = false
        if (::pad.isInitialized) pad.releaseAll()           // screen off / app hidden: let go of everything
        attached?.removeListener(this); attached = null
        main.removeCallbacks(attachRetry)
        super.onStop()
    }

    override fun onPause() {
        if (::pad.isInitialized) pad.releaseAll()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars() else if (::pad.isInitialized) pad.releaseAll()
    }

    /** The service starts asynchronously; keep trying until it's there. */
    private val attachRetry = Runnable { tryAttach() }
    private fun tryAttach() {
        if (!started || attached != null) return
        val s = service
        if (s == null) { main.postDelayed(attachRetry, 100); return }
        attached = s
        s.addListener(this)
    }

    private fun goConnect(message: String?) {
        startActivity(Intent(this, ConnectActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .apply { if (message != null) putExtra("message", message) })
        finish()
    }

    // ---------------------------------------------------------------- service -> screen
    override fun onStatus(s: CouchPadService.Status) {
        if (!::pad.isInitialized) return
        if (s.phase == CouchPadService.Phase.STOPPED) {
            if (s.origin.isNotEmpty() || s.message != null) goConnect(s.message)
            return
        }
        val connected = s.phase == CouchPadService.Phase.CONNECTED
        dot.background = rounded(if (connected) C.OK else C.WARN, dp(5).toFloat())
        playerText.text = if (s.player > 0) "P${s.player}" else "…"
        msText.text = if (connected && s.rttMs >= 0) "${s.rttMs} ms" else ""
        pad.player = s.player
        val msg = when (s.phase) {
            CouchPadService.Phase.CONNECTING -> "Connecting to ${Net.shortOrigin(s.origin)}…"
            CouchPadService.Phase.RECONNECTING -> "Reconnecting… your controller is kept on the PC" + (s.message?.let { "\n$it" } ?: "")
            else -> s.message
        }
        banner.text = msg ?: ""
        banner.visibility = if (msg.isNullOrEmpty()) View.GONE else View.VISIBLE
        if (connected && s.player > 0 && s.player != shownPlayer) {
            shownPlayer = s.player
            showFlash(s.player)
            maybeAskBattery()
        }
    }

    override fun onBuzz(player: Int) = showFlash(player)

    // ---------------------------------------------------------------- pad -> service
    override fun onPadState(mask: Int, lx: Float, ly: Float, rx: Float, ry: Float, urgent: Boolean) {
        service?.sendState(mask, lx, ly, rx, ry, urgent)
    }

    override fun onSelectionChanged(c: Control?) = showInspector(c)
    override fun onControlEdited(c: Control) = showInspector(c)

    // ---------------------------------------------------------------- back button
    private fun lockBackButton() {
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { handleBack() }
        }
    }

    @Deprecated("Android 12 and older")
    @Suppress("DEPRECATION")
    override fun onBackPressed() = handleBack()      // never leaves the controller

    private fun handleBack() {
        when {
            inspector.visibility == View.VISIBLE -> pad.select(null)
            menu.visibility == View.VISIBLE -> closeMenu()
            pad.editing -> toast("Tap Save or Cancel to leave the editor")
            else -> {
                val now = SystemClock.uptimeMillis()
                if (now - lastBackToast > 3000) {
                    lastBackToast = now
                    toast("Back is locked while you play. To leave: ⚙ → Disconnect")
                }
            }
        }
    }

    // ---------------------------------------------------------------- layouts
    private fun loadLayouts() {
        layouts.clear()
        layouts.putAll(Presets.all())
        runCatching {
            val o = JSONObject(prefs.customLayoutsJson)
            for (k in o.keys()) o.optJSONObject(k)?.let { layouts["c:$k"] = Layout.fromJson(it).also { l -> l.name = k } }
        }
    }

    private fun applyLayout(id: String) {
        val l = layouts[id] ?: layouts.getValue("p:party")
        currentId = if (layouts.containsKey(id)) id else "p:party"
        prefs.layoutId = currentId
        pad.layout = l.deepCopy()
        pad.refreshTheme()
    }

    /** Layouts saved on the PC are shared by every phone. */
    private fun fetchLayouts() {
        val o = origin
        if (o.isEmpty()) return
        Thread {
            val json = Net.fetchLayouts(this, o) ?: return@Thread
            runOnUiThread {
                if (isFinishing || !::pad.isInitialized) return@runOnUiThread
                prefs.customLayoutsJson = json.toString()
                loadLayouts()
                if (!pad.editing && currentId.startsWith("c:")) applyLayout(currentId)
            }
        }.start()
    }

    // ---------------------------------------------------------------- UI
    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(C.BG) }
        pad = PadView(this, prefs) { CouchPadService.instance?.haptics }
        pad.listener = this
        root.addView(pad, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // keep Android's edge-swipe "back" gesture away from thumbs on the sticks
        if (Build.VERSION.SDK_INT >= 29) {
            pad.addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
                val w = r - l; val h = b - t
                val band = dp(200)
                val top = ((h * 0.62f).toInt() - band / 2).coerceIn(0, (h - band).coerceAtLeast(0))
                v.systemGestureExclusionRects = listOf(Rect(0, top, w / 2, top + band), Rect(w / 2, top, w, top + band))
            }
        }

        // status pill: ● P2 12 ms ⚙
        hud = hbox(8).apply {
            background = rounded(0x99000000.toInt(), dp(20).toFloat(), 0x22FFFFFF, dp(1))
            setPadding(dp(12), dp(3), dp(4), dp(3))
        }
        dot = View(this).apply { background = rounded(C.WARN, dp(5).toFloat()) }
        playerText = label("…", 14f, C.TEXT, true)
        msText = label("", 13f, C.MUTED)
        val gear = label("⚙", 18f, C.TEXT).apply {
            setPadding(dp(10), dp(2), dp(10), dp(2))
            background = rounded(0x22FFFFFF, dp(16).toFloat())
            setOnClickListener { if (menu.visibility == View.VISIBLE) closeMenu() else openMenu() }
        }
        // ⚠ while the phone may still freeze CouchPad with the screen off; tap to fix
        batteryWarn = label("⚠", 18f, C.WARN, true).apply {
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = rounded(0x33F2B632, dp(16).toFloat())
            visibility = View.GONE
            setOnClickListener { openBatterySetting() }
        }
        hud.addView(dot, LinearLayout.LayoutParams(dp(10), dp(10)))
        hud.addView(playerText); hud.addView(msText); hud.addView(batteryWarn); hud.addView(gear)
        root.addView(hud, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(6) })

        banner = label("", 14f, C.TEXT).apply {
            gravity = Gravity.CENTER
            background = rounded(0xDD000000.toInt(), dp(12).toFloat(), C.LINE, dp(1))
            setPadding(dp(14), dp(8), dp(14), dp(8))
            visibility = View.GONE
        }
        root.addView(banner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(14) })

        flash = label("", 96f, Color.WHITE, true).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        root.addView(flash, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        menu = ScrollView(this).apply { background = panel(); visibility = View.GONE; elevation = dp(8).toFloat() }
        root.addView(menu, sidePanelParams(right = true))

        inspector = ScrollView(this).apply { background = panel(); visibility = View.GONE; elevation = dp(8).toFloat() }
        root.addView(inspector, sidePanelParams(right = true))

        editBar = HorizontalScrollView(this).apply {
            background = rounded(0xE6000000.toInt(), dp(14).toFloat(), C.LINE, dp(1))
            visibility = View.GONE; isHorizontalScrollBarEnabled = false; elevation = dp(8).toFloat()
        }
        val bar = hbox(6).apply { setPadding(dp(6), dp(6), dp(6), dp(6)) }
        bar.addView(button("+ Button") { addControl(Control(type = "button", input = "A", size = 20f, color = Inputs.DEFAULT_COLOR.getValue("A"))) })
        bar.addView(button("+ Stick") { addControl(Control(type = "stick", side = "R", size = 30f)) })
        bar.addView(button("+ D-pad") { addControl(Control(type = "dpad", size = 28f)) })
        styleBtn = button("Style") {
            pad.layout.theme = if (pad.layout.party) "default" else "party"
            pad.refreshTheme(); updateStyleBtn()
        }
        bar.addView(styleBtn)
        layoutName = input("Layout name", "", 40).apply { minWidth = dp(150) }
        bar.addView(layoutName)
        bar.addView(button("Cancel", "ghost") { exitEdit(save = false) })
        bar.addView(button("Save", "primary") { saveLayout() })
        editBar.addView(bar)
        root.addView(editBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(6); leftMargin = dp(8); rightMargin = dp(8) })

        setContentView(root)
    }

    private fun sidePanelParams(right: Boolean) = FrameLayout.LayoutParams(
        minOf(dp(340), (resources.displayMetrics.widthPixels * 0.48f).toInt()), ViewGroup.LayoutParams.MATCH_PARENT,
        if (right) Gravity.END else Gravity.START).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) }

    private fun showFlash(player: Int) {
        flash.text = "P$player"
        flash.setBackgroundColor((playerColor(player) and 0x00FFFFFF) or 0xE0000000.toInt())
        flash.alpha = 1f; flash.visibility = View.VISIBLE
        flash.animate().cancel()
        flash.animate().alpha(0f).setStartDelay(900).setDuration(600).withEndAction { flash.visibility = View.GONE }.start()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ---------------------------------------------------------------- menu
    private fun openMenu() {
        pad.releaseAll()
        val box = vbox(10, 16)
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(label("Menu", 18f, C.TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(button("✕") { closeMenu() })
        box.addView(head)

        // layout picker
        box.addView(heading("Layout"))
        val ids = layouts.keys.toList()
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@ControllerActivity, android.R.layout.simple_spinner_dropdown_item,
                ids.map { (if (it.startsWith("c:")) "★ " else "") + layouts.getValue(it).name })
            setSelection(ids.indexOf(currentId).coerceAtLeast(0), false)
            background = rounded(C.PANEL2, dp(10).toFloat(), C.LINE, dp(1))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (ids[pos] != currentId) { applyLayout(ids[pos]); openMenu() }
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }
        box.addView(spinner)
        val layoutRow = hbox(8)
        layoutRow.addView(button("Customize layout", "primary") { enterEdit() })
        if (currentId.startsWith("c:")) layoutRow.addView(button("Delete", "danger") { confirmDeleteLayout() })
        box.addView(layoutRow)

        // feel
        box.addView(heading("Feel"))
        box.addView(slider("Stick dead zone", 0f, 0.4f, prefs.deadZone, ::pct) { prefs.deadZone = it })
        box.addView(slider("Full speed at", 0.4f, 1f, prefs.fullTilt, { "${pct(it)} tilt" }) { prefs.fullTilt = it })
        box.addView(slider("Button opacity", 0.2f, 1f, prefs.opacity, ::pct) { prefs.opacity = it; pad.invalidate() })
        box.addView(toggle("Floating sticks follow your thumb", prefs.follow) { prefs.follow = it })

        // haptics
        box.addView(heading("Haptics"))
        box.addView(slider("Button feel", 0f, 1f, prefs.hapticStrength, { if (it < 0.01f) "Off" else pct(it) }) { prefs.hapticStrength = it })
        box.addView(toggle("Soft click when you let go", prefs.releaseClick) { prefs.releaseClick = it })
        box.addView(toggle("Bump when the stick hits full speed", prefs.stickBump) { prefs.stickBump = it })
        box.addView(toggle("Game rumble", prefs.rumble) { prefs.rumble = it; if (!it) service?.haptics?.rumble(0, 0) })
        box.addView(slider("Rumble strength", 0.1f, 1f, prefs.rumbleStrength, ::pct) { prefs.rumbleStrength = it })
        box.addView(button("Try the haptics") { tryHaptics() })

        // player
        box.addView(heading("Player"))
        val nameIn = input("Your name", prefs.name, 20, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val nameRow = hbox(8)
        nameRow.addView(nameIn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        nameRow.addView(button("Save") { service?.setName(nameIn.text.toString().trim().take(20)); toast("Name saved") })
        box.addView(nameRow)

        // connection
        box.addView(heading("Connection"))
        box.addView(label("PC: ${Net.shortOrigin(origin)}\nStays connected with the screen off or in the background, " +
            "until you press Disconnect.", 13f, C.MUTED))
        if (!ignoringBatteryOptimizations()) {
            box.addView(button("Let it run with the screen off (battery setting)") { openBatterySetting() })
        }
        box.addView(button("Disconnect", "danger") { confirmDisconnect() })

        menu.removeAllViews(); menu.addView(box)
        menu.visibility = View.VISIBLE
    }

    private fun closeMenu() { menu.visibility = View.GONE }

    private fun tryHaptics() {
        val h = service?.haptics ?: return
        h.press()
        main.postDelayed({ h.release() }, 160)
        main.postDelayed({ h.bump() }, 420)
        main.postDelayed({ h.rumble(200, 120) }, 700)
        main.postDelayed({ h.rumble(0, 0) }, 1300)
    }

    private fun confirmDisconnect() {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Disconnect?")
            .setMessage("This unplugs your controller from the PC. In a game, you'd have to join again.")
            .setPositiveButton("Disconnect") { _, _ -> CouchPadService.disconnect(this) }
            .setNegativeButton("Keep playing", null)
            .show()
    }

    private fun confirmDeleteLayout() {
        val name = currentId.removePrefix("c:")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Delete \"$name\"?")
            .setMessage("It is removed from the PC for every phone.")
            .setPositiveButton("Delete") { _, _ ->
                val o = origin
                Thread {
                    val ok = Net.deleteLayout(this, o, name)
                    runOnUiThread {
                        if (!ok) { toast("Could not reach the PC"); return@runOnUiThread }
                        runCatching { prefs.customLayoutsJson = JSONObject(prefs.customLayoutsJson).apply { remove(name) }.toString() }
                        loadLayouts(); applyLayout("p:party"); openMenu(); toast("Layout deleted")
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------------------------------------------------------- battery
    private fun ignoringBatteryOptimizations() =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    /**
     * Phones like OnePlus/Oppo/Xiaomi freeze apps the moment the screen turns off, foreground
     * service or not, unless the app may run in the background. Without that, the controller drops
     * with the screen off, so ask on every connect until it's allowed.
     */
    private fun maybeAskBattery() {
        updateBatteryWarning()
        if (askedThisRun || ignoringBatteryOptimizations()) return
        askedThisRun = true
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Stay connected with the screen off")
            .setMessage("Your phone pauses apps in the background to save battery, which would drop your controller " +
                "when the screen turns off. Tap Allow, then Allow again on the next screen.")
            .setPositiveButton("Allow") { _, _ -> openBatterySetting() }
            .setNegativeButton("Not now", null)
            .show()
    }

    private fun updateBatteryWarning() {
        if (::batteryWarn.isInitialized) batteryWarn.visibility = if (ignoringBatteryOptimizations()) View.GONE else View.VISIBLE
    }

    override fun onResume() {
        super.onResume()
        updateBatteryWarning()
    }

    companion object {
        /** Ask about the battery setting once per app start, not once ever. */
        private var askedThisRun = false
    }

    /** Android's one-tap "Let app always run in background?" dialog; falls back to CouchPad's App info page. */
    private fun openBatterySetting() {
        runCatching {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }.onFailure {
            toast("Battery → Unrestricted (Allow background activity)")
            runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
        }
    }

    // ---------------------------------------------------------------- editor
    private var editOriginal: Layout? = null

    private fun enterEdit() {
        closeMenu()
        editOriginal = pad.layout.deepCopy()
        pad.editing = true
        layoutName.setText(if (currentId.startsWith("p:")) pad.layout.name + " (mine)" else pad.layout.name)
        updateStyleBtn()
        hud.visibility = View.GONE
        editBar.visibility = View.VISIBLE
        toast("Drag to move · blue dot to resize · tap to edit")
    }

    private fun exitEdit(save: Boolean) {
        pad.select(null)
        pad.editing = false
        if (!save) editOriginal?.let { pad.layout = it; pad.refreshTheme() }
        editOriginal = null
        editBar.visibility = View.GONE
        inspector.visibility = View.GONE
        hud.visibility = View.VISIBLE
    }

    private fun updateStyleBtn() { styleBtn.text = if (pad.layout.party) "Style: Party colours" else "Style: Classic" }

    private fun addControl(c: Control) {
        c.x = 50f; c.y = 50f
        pad.layout.controls += c
        pad.select(c)
    }

    private fun saveLayout() {
        var name = layoutName.text.toString().trim().take(40).ifEmpty { "My layout" }
        if (Presets.all().values.any { it.name == name }) name += " (mine)"
        val l = pad.layout.deepCopy().also { it.name = name }
        val o = origin
        Thread {
            val err = Net.saveLayout(this, o, l)
            runOnUiThread {
                if (err != null) { toast("Could not save on the PC: $err"); return@runOnUiThread }
                runCatching { prefs.customLayoutsJson = JSONObject(prefs.customLayoutsJson).put(name, l.toJson()).toString() }
                loadLayouts()
                exitEdit(save = true)
                applyLayout("c:$name")
                toast("Saved \"$name\" — every phone can use it now")
            }
        }.start()
    }

    /** Side panel for the selected control: remap, label, shape, colour, size, haptics. */
    private fun showInspector(c: Control?) {
        if (c == null || !pad.editing) { inspector.visibility = View.GONE; return }
        (inspector.layoutParams as FrameLayout.LayoutParams).gravity = if (c.x > 50) Gravity.START else Gravity.END
        inspector.requestLayout()
        val box = vbox(10, 14)
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(label(when (c.type) { "button" -> "Button"; "stick" -> "Thumbstick"; else -> "D-pad" }, 17f, C.TEXT, true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(button("✕") { pad.select(null) })
        box.addView(head)
        val refresh = { pad.invalidate(); showInspector(c) }

        when (c.type) {
            "button" -> {
                box.addView(label("Sends (tap to remap)", 13f, C.MUTED))
                val grid = GridLayout(this).apply { columnCount = 4 }
                for ((key, _) in Inputs.BITS) {
                    val b = button(Inputs.CHIP_TEXT[key] ?: key, if (key == c.input) "primary" else "") {
                        if (c.color == (Inputs.DEFAULT_COLOR[c.input] ?: Inputs.GREY)) c.color = Inputs.DEFAULT_COLOR[key] ?: Inputs.GREY
                        c.input = key; refresh()
                    }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(dp(4), dp(8), dp(4), dp(8)) }
                    grid.addView(b, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                        width = 0; setMargins(dp(2), dp(2), dp(2), dp(2))
                    })
                }
                box.addView(grid)
                box.addView(label("Label (optional)", 13f, C.MUTED))
                box.addView(input("e.g. Chop", c.label, 12).apply {
                    addTextChangedListener(object : TextWatcher {
                        override fun afterTextChanged(s: Editable?) { c.label = s?.toString() ?: ""; pad.invalidate() }
                        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                    })
                })
                box.addView(label("Shape", 13f, C.MUTED))
                val shapes = hbox(6)
                for ((key, title) in listOf("circle" to "Circle", "pill" to "Pill", "square" to "Square", "zone" to "Giant zone")) {
                    shapes.addView(button(title, if (c.shape == key) "primary" else "") {
                        if (key == "zone" && c.shape != "zone") { c.w = 30f; c.h = 40f }
                        c.shape = key; refresh()
                    })
                }
                box.addView(HorizontalScrollView(this).apply { addView(shapes); isHorizontalScrollBarEnabled = false })
                if (!pad.layout.party) {
                    box.addView(label("Colour", 13f, C.MUTED))
                    val sw = hbox(8)
                    for (col in Inputs.SWATCHES) {
                        sw.addView(View(this).apply {
                            background = rounded(Color.parseColor(col), dp(17).toFloat(), if (col == c.color) Color.WHITE else Color.TRANSPARENT, dp(3))
                            setOnClickListener { c.color = col; refresh() }
                        }, LinearLayout.LayoutParams(dp(34), dp(34)))
                    }
                    box.addView(HorizontalScrollView(this).apply { addView(sw); isHorizontalScrollBarEnabled = false })
                }
                if (c.shape == "zone") {
                    box.addView(slider("Width", 5f, 100f, c.w, { "${it.toInt()}%" }) { c.w = it; pad.invalidate() })
                    box.addView(slider("Height", 5f, 100f, c.h, { "${it.toInt()}%" }) { c.h = it; pad.invalidate() })
                } else {
                    box.addView(slider("Size", 6f, 75f, c.size, { "${it.toInt()}" }) { c.size = it; pad.invalidate() })
                }
                box.addView(toggle("Vibrate when pressed", c.haptic) { c.haptic = it })
            }
            "stick" -> {
                box.addView(label("Acts as", 13f, C.MUTED))
                val sides = hbox(6)
                for ((key, title) in listOf("L" to "Left stick", "R" to "Right stick", "D" to "D-pad")) {
                    sides.addView(button(title, if (c.side == key) "primary" else "") { c.side = key; refresh() })
                }
                box.addView(sides)
                box.addView(toggle("Floating (appears where you touch on its half)", c.floating) { c.floating = it; pad.invalidate() })
                box.addView(slider("Size", 6f, 75f, c.size, { "${it.toInt()}" }) { c.size = it; pad.invalidate() })
            }
            else -> {
                box.addView(slider("Size", 6f, 75f, c.size, { "${it.toInt()}" }) { c.size = it; pad.invalidate() })
                box.addView(toggle("Vibrate when pressed", c.haptic) { c.haptic = it })
            }
        }
        val row = hbox(8)
        row.addView(button("Duplicate") {
            val n = c.copy().apply { x = (x + 6).coerceAtMost(100f); y = (y + 6).coerceAtMost(100f) }
            pad.layout.controls += n; pad.select(n)
        })
        row.addView(button("Delete", "danger") { pad.layout.controls.remove(c); pad.select(null) })
        box.addView(row)

        inspector.removeAllViews(); inspector.addView(box)
        inspector.visibility = View.VISIBLE
    }

    // ---------------------------------------------------------------- immersive
    @Suppress("DEPRECATION")
    private fun hideBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
        }
    }
}
