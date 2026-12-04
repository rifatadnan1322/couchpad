package com.couchpad.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/** First screen: pick your name and a PC. If a session is still running, jumps straight to the controller. */
class ConnectActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var list: LinearLayout
    private lateinit var errorText: TextView
    private lateinit var nameIn: android.widget.EditText
    private lateinit var addrIn: android.widget.EditText
    private var pendingOrigin: String? = null
    private var searching = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val link = linkedOrigin(intent)             // opened via "Open in the CouchPad app"
        if (link == null && sessionRunning()) { openController(); return }
        buildUi()
        intent?.getStringExtra("message")?.let { showError(it) }
        if (link != null) { connect(link); return }
        search()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra("message")?.let { showError(it) }
        linkedOrigin(intent)?.let { if (::nameIn.isInitialized) connect(it) }
    }

    private fun linkedOrigin(i: Intent?): String? =
        i?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString?.let(Net::originFromLink)

    @Deprecated("Activity result API needs AndroidX; this app has none")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SCAN && resultCode == RESULT_OK) {
            data?.getStringExtra(ScanActivity.EXTRA_ORIGIN)?.let { connect(it) }
        }
    }

    @Suppress("DEPRECATION")
    private fun scan() = startActivityForResult(Intent(this, ScanActivity::class.java), REQ_SCAN)

    companion object { private const val REQ_SCAN = 7 }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    private fun sessionRunning(): Boolean {
        val s = CouchPadService.instance
        if (s != null && s.status.phase != CouchPadService.Phase.STOPPED) return true
        // the player never pressed Disconnect (e.g. phone restarted the app): resume
        if (prefs.activeOrigin.isNotEmpty()) { CouchPadService.start(this, prefs.activeOrigin); return true }
        return false
    }

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(C.BG) }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        // left: name + manual address
        val left = vbox(10, 18).apply { background = panel() }
        left.addView(label("CouchPad", 28f, C.TEXT, true))
        left.addView(label("Turn this phone into an Xbox controller for your PC.", 14f, C.MUTED))
        errorText = label("", 14f, C.DANGER).apply { visibility = View.GONE }
        left.addView(errorText)
        left.addView(label("Your name", 13f, C.MUTED))
        nameIn = input("e.g. Mom", prefs.name, 20, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        left.addView(nameIn)
        left.addView(button("📷  Scan QR code on the PC", "primary") { scan() }.apply {
            setPadding(dp(14), dp(14), dp(14), dp(14))
        })
        if (prefs.lastOrigin.isNotEmpty()) {
            left.addView(button("Reconnect to ${Net.shortOrigin(prefs.lastOrigin)}") { connect(prefs.lastOrigin) })
        }
        left.addView(label("PC address (shown in the CouchPad window on the PC)", 13f, C.MUTED))
        addrIn = input("192.168.1.23:8765", if (prefs.lastOrigin.isNotEmpty()) Net.shortOrigin(prefs.lastOrigin) else "", 60,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        left.addView(addrIn)
        left.addView(button("Connect") {
            val o = Net.normalizeOrigin(addrIn.text.toString())
            if (o == null) showError("That address doesn't look right. Example: 192.168.1.23:8765") else connect(o)
        })

        // right: PCs found on the Wi-Fi
        val right = vbox(10, 18).apply { background = panel() }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(label("PCs on this Wi-Fi", 17f, C.TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(button("Search again") { search() })
        right.addView(head)
        list = vbox(10)
        right.addView(list)

        row.addView(ScrollView(this).apply { addView(left) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        row.addView(View(this), LinearLayout.LayoutParams(dp(14), 1))
        row.addView(ScrollView(this).apply { addView(right) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.2f))
        root.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
    }

    private fun showError(msg: String) {
        if (!::errorText.isInitialized) return
        errorText.text = msg
        errorText.visibility = if (msg.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun search() {
        if (searching) return
        searching = true
        list.removeAllViews()
        list.addView(hbox(10).apply {
            addView(ProgressBar(this@ConnectActivity).apply { isIndeterminate = true }, LinearLayout.LayoutParams(dp(22), dp(22)))
            addView(label("Looking for CouchPad on your Wi-Fi…", 14f, C.MUTED))
        })
        Thread {
            val found = Net.discover(this)
            runOnUiThread {
                searching = false
                if (isFinishing) return@runOnUiThread
                list.removeAllViews()
                if (found.isEmpty()) {
                    list.addView(label("No PC found. Make sure CouchPad Server is running on the PC and this phone " +
                        "is on the same Wi-Fi. You can also type the address on the left.", 14f, C.MUTED))
                }
                for (pc in found) {
                    list.addView(button("🖥  ${pc.name}\n${Net.shortOrigin(pc.origin)}  ·  ${pc.players}/${pc.max} controllers") {
                        connect(pc.origin)
                    }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14)) })
                }
            }
        }.start()
    }

    private fun connect(origin: String) {
        prefs.name = nameIn.text.toString().trim().take(20)
        // Android 13+: allow the "connected as Player N · Disconnect" notification
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingOrigin = origin
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            return
        }
        start(origin)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        pendingOrigin?.let { pendingOrigin = null; start(it) }   // works either way; the notice is just nicer
    }

    private fun start(origin: String) {
        CouchPadService.start(this, origin)
        openController()
    }

    private fun openController() {
        startActivity(Intent(this, ControllerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    @Suppress("DEPRECATION")
    private fun hideBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)          // use the space beside the camera cutout too
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        }
    }
}
