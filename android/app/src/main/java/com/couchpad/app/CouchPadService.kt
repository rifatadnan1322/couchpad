package com.couchpad.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Holds the connection to the PC as an Android foreground service, so it survives the screen
 * turning off, switching apps, the back button and Wi-Fi hiccups. It stops ONLY when the player
 * presses Disconnect (in the app or in the notification) or the PC unplugs this controller.
 */
class CouchPadService : Service() {

    enum class Phase { CONNECTING, CONNECTED, RECONNECTING, STOPPED }

    data class Status(val phase: Phase, val player: Int, val rttMs: Int, val message: String?, val origin: String)

    interface Listener {
        fun onStatus(s: Status)
        fun onBuzz(player: Int) {}
    }

    companion object {
        private const val TAG = "CouchPad"
        private const val ACTION_START = "com.couchpad.app.START"
        private const val ACTION_DISCONNECT = "com.couchpad.app.DISCONNECT"
        private const val EXTRA_ORIGIN = "origin"
        private const val CHANNEL = "controller"
        private const val NOTIF_ID = 1
        private const val PING_MS = 1000L
        private const val DEAD_AFTER_MS = 4000L
        private const val SEND_INTERVAL_MS = 8L
        private val BACKOFF = longArrayOf(250, 500, 1000, 2000, 3000)

        /** The running service (same process), or null. */
        @Volatile var instance: CouchPadService? = null
            private set

        fun start(ctx: Context, origin: String) {
            val i = Intent(ctx, CouchPadService::class.java).setAction(ACTION_START).putExtra(EXTRA_ORIGIN, origin)
            ctx.startForegroundService(i)
        }

        fun disconnect(ctx: Context) {
            instance?.stop(byUser = true, message = null)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<Listener>()
    private lateinit var prefs: Prefs
    lateinit var haptics: Haptics
        private set

    private var origin = ""
    private var ws: WebSocket? = null
    private var gen = 0                         // ignores callbacks from older sockets
    private var attempt = 0
    private var stopping = false
    private var startedForeground = false

    @Volatile var status = Status(Phase.STOPPED, 0, -1, null, "")
        private set
    private var lastMsgAt = 0L
    private var rtt = -1

    private var wakeLock: PowerManager.WakeLock? = null
    private val wifiLocks = mutableListOf<WifiManager.WifiLock>()
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    // latest pad state, re-sent after every reconnect
    private var stateJson = neutralJson()
    private var lastSentJson = ""
    private var lastSendAt = 0L
    private var flushPending = false

    // ---------------------------------------------------------------- lifecycle
    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        haptics = Haptics(this, prefs)
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> { stop(byUser = true, message = null); return START_NOT_STICKY }
            ACTION_START -> {
                val o = intent.getStringExtra(EXTRA_ORIGIN).orEmpty()
                if (o.isEmpty()) { stopSelf(); return START_NOT_STICKY }
                begin(o)
            }
            else -> {
                // restarted by Android after being killed: resume the session the player never ended
                val o = prefs.activeOrigin
                if (o.isEmpty()) { stopSelf(); return START_NOT_STICKY }
                begin(o)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        teardown()
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun addListener(l: Listener) { listeners += l; l.onStatus(status) }
    fun removeListener(l: Listener) { listeners -= l }

    // ---------------------------------------------------------------- session
    private fun begin(o: String) {
        if (!enterForeground()) { stopSelf(); return }
        if (o == origin && status.phase != Phase.STOPPED) return   // already on it
        if (origin.isNotEmpty() && o != origin) closeSocket()        // switching PCs
        origin = o
        stopping = false
        prefs.activeOrigin = o
        prefs.lastOrigin = o
        acquireLocks()
        watchNetwork()
        attempt = 0
        connect()
        main.removeCallbacks(pingTask); main.postDelayed(pingTask, PING_MS)
    }

    /** Ends the session. byUser: the player pressed Disconnect (tells the PC to unplug the controller). */
    fun stop(byUser: Boolean, message: String?) {
        if (stopping) return
        stopping = true
        if (byUser) ws?.send("""{"t":"bye"}""")
        prefs.activeOrigin = ""
        setStatus(Phase.STOPPED, message = message)
        // give the "bye" a moment to leave, then close
        main.postDelayed({ teardown(); stopForegroundCompat(); stopSelf() }, if (byUser) 150 else 0)
    }

    private fun teardown() {
        main.removeCallbacksAndMessages(null)
        closeSocket()
        haptics.stop()
        releaseLocks()
        netCallback?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        netCallback = null
    }

    private fun closeSocket() {
        gen++
        ws?.let { runCatching { it.close(1000, null) } }
        ws = null
    }

    private fun connect() {
        if (stopping) return
        closeSocket()
        val myGen = gen
        setStatus(if (attempt == 0 && status.phase != Phase.RECONNECTING) Phase.CONNECTING else Phase.RECONNECTING)
        val url = origin.replaceFirst("http://", "ws://") + "/ws"
        val req = Request.Builder().url(url).build()
        ws = Net.client(this).newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val hello = JSONObject().put("t", "hello").put("id", prefs.clientId).put("name", prefs.name)
                    .put("hold", true).put("client", "android")
                webSocket.send(hello.toString())
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                main.post { if (myGen == gen) handle(text) }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                main.post { if (myGen == gen) lost("${t.javaClass.simpleName}: ${t.message}") }
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                main.post { if (myGen == gen) lost("closed $code") }
            }
        })
    }

    private fun lost(why: String) {
        if (stopping) return
        Log.i(TAG, "connection lost: $why")
        ws = null
        gen++
        val delay = BACKOFF[attempt.coerceAtMost(BACKOFF.size - 1)]
        attempt++
        setStatus(Phase.RECONNECTING, message = status.message)
        main.removeCallbacks(reconnectTask)
        main.postDelayed(reconnectTask, delay)
    }

    private val reconnectTask = Runnable { connect() }

    private fun handle(text: String) {
        lastMsgAt = SystemClock.uptimeMillis()
        val m = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (m.optString("t")) {
            "welcome" -> {
                attempt = 0
                lastSentJson = ""
                setStatus(Phase.CONNECTED, player = m.optInt("player"), message = null)
                flush()                       // re-assert whatever the player is holding right now
            }
            "player" -> setStatus(status.phase, player = m.optInt("n"))
            "p" -> {
                val ts = m.optLong("ts", -1)
                if (ts > 0) { rtt = (SystemClock.uptimeMillis() - ts).toInt(); setStatus(status.phase) }
            }
            "rumble" -> haptics.rumble(m.optInt("l"), m.optInt("s"))
            "buzz" -> { haptics.identify(); val n = m.optInt("n"); listeners.forEach { it.onBuzz(n) } }
            "error" -> {
                setStatus(status.phase, message = m.optString("msg"))
                attempt = BACKOFF.size        // e.g. all 4 controllers busy: keep retrying, slowly
            }
            "replaced" -> stop(byUser = false, message = "This controller was opened somewhere else.")
            "kicked" -> stop(byUser = false, message = "The PC unplugged this controller.")
        }
    }

    private val pingTask = object : Runnable {
        override fun run() {
            if (stopping) return
            val now = SystemClock.uptimeMillis()
            if (status.phase == Phase.CONNECTED) {
                if (now - lastMsgAt > DEAD_AFTER_MS) {
                    // PC went quiet (Wi-Fi gone, PC asleep): drop this socket and reconnect
                    ws?.cancel()
                    lost("no answer for ${now - lastMsgAt} ms")
                } else {
                    ws?.send("""{"t":"p","ts":$now${if (rtt >= 0) ",\"rtt\":$rtt" else ""}}""")
                }
            }
            main.postDelayed(this, PING_MS)
        }
    }

    // ---------------------------------------------------------------- input from the pad
    /** Called by the pad on every change. Buttons go out at once; stick moves at most every 8 ms. */
    fun sendState(mask: Int, lx: Float, ly: Float, rx: Float, ry: Float, urgent: Boolean) {
        stateJson = buildString {
            append("{\"t\":\"s\",\"b\":").append(mask and 0xffff)
            append(",\"lt\":").append(if (mask and Inputs.LT != 0) 1 else 0)
            append(",\"rt\":").append(if (mask and Inputs.RT != 0) 1 else 0)
            append(",\"lx\":").append(r3(lx)).append(",\"ly\":").append(r3(ly))
            append(",\"rx\":").append(r3(rx)).append(",\"ry\":").append(r3(ry)).append('}')
        }
        val now = SystemClock.uptimeMillis()
        if (urgent || now - lastSendAt >= SEND_INTERVAL_MS) flush()
        else if (!flushPending) { flushPending = true; main.postDelayed(flushTask, SEND_INTERVAL_MS - (now - lastSendAt)) }
    }

    private val flushTask = Runnable { flush() }

    private fun flush() {
        flushPending = false
        main.removeCallbacks(flushTask)
        if (status.phase != Phase.CONNECTED || stateJson == lastSentJson) return
        if (ws?.send(stateJson) == true) { lastSentJson = stateJson; lastSendAt = SystemClock.uptimeMillis() }
    }

    fun setName(name: String) {
        prefs.name = name
        ws?.send(JSONObject().put("t", "name").put("name", name).toString())
    }

    // ---------------------------------------------------------------- status + notification
    private fun setStatus(phase: Phase, player: Int = status.player, message: String? = status.message) {
        val old = status
        status = Status(phase, player, if (phase == Phase.CONNECTED) rtt else -1, message, origin)
        listeners.forEach { it.onStatus(status) }
        if (phase != Phase.STOPPED && (old.phase != phase || old.player != player || old.message != message)) {
            runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification()) }
        }
    }

    private fun createChannel() {
        // normal rank so the Disconnect button sits with the other notifications, not folded away
        // at the bottom - but silent: no sound, no vibration
        val ch = NotificationChannel(CHANNEL, "Controller connection", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Shown while this phone is plugged into the PC as a controller"
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel("connection")   // 2.0.0's low-ranked channel
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, ControllerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val disconnect = PendingIntent.getService(this, 1, Intent(this, CouchPadService::class.java)
            .setAction(ACTION_DISCONNECT), PendingIntent.FLAG_IMMUTABLE)
        val title = when (status.phase) {
            Phase.CONNECTED -> if (status.player > 0) "Connected as Player ${status.player}" else "Connected"
            Phase.CONNECTING -> "Connecting…"
            else -> "Reconnecting… (controller kept on the PC)"
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(status.message ?: "CouchPad · ${Net.shortOrigin(origin)}")
            .setColor(playerColor(status.player.coerceAtLeast(1)))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Disconnect", disconnect).build())
            .setCategory(Notification.CATEGORY_SERVICE)
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
    }

    private fun enterForeground(): Boolean {
        if (startedForeground) return true
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIF_ID, buildNotification())
            }
            startedForeground = true
            true
        } catch (e: Exception) {
            Log.w(TAG, "could not start in foreground", e)
            false
        }
    }

    private fun stopForegroundCompat() {
        if (!startedForeground) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        startedForeground = false
    }

    // ---------------------------------------------------------------- keep alive
    private fun acquireLocks() {
        if (wakeLock == null) {
            // keeps the CPU (and so the connection) awake while the screen is off
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "couchpad:connection").apply {
                    setReferenceCounted(false); acquire(12 * 60 * 60 * 1000L)
                }
        }
        if (wifiLocks.isEmpty()) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val modes = if (Build.VERSION.SDK_INT >= 29) listOf(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, WifiManager.WIFI_MODE_FULL_HIGH_PERF)
                        else listOf(WifiManager.WIFI_MODE_FULL_HIGH_PERF)
            for (mode in modes) {
                runCatching { wm.createWifiLock(mode, "couchpad:$mode").apply { setReferenceCounted(false); acquire() } }
                    .onSuccess { wifiLocks += it }
            }
        }
    }

    private fun releaseLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLocks.forEach { runCatching { if (it.isHeld) it.release() } }
        wifiLocks.clear()
    }

    /** Reconnect the moment Wi-Fi comes back instead of waiting for the next retry. */
    private fun watchNetwork() {
        if (netCallback != null) return
        val cm = getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                main.post {
                    if (!stopping && status.phase != Phase.CONNECTED) {
                        attempt = 0
                        main.removeCallbacks(reconnectTask)
                        main.postDelayed(reconnectTask, 300)
                    }
                }
            }
        }
        runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb)
            netCallback = cb
        }
    }

    private fun neutralJson() = """{"t":"s","b":0,"lt":0,"rt":0,"lx":0,"ly":0,"rx":0,"ry":0}"""
    private fun r3(v: Float): String = if (v == 0f) "0" else String.format(Locale.US, "%.3f", v)
}
