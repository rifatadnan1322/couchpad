package com.couchpad.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

object Net {
    const val DISCOVERY_PORT = 8766
    const val DEFAULT_PORT = 8765

    /**
     * The Wi-Fi network, if any. Phones with mobile data on may route LAN addresses over the
     * mobile network when the Wi-Fi has no internet; binding to Wi-Fi avoids that.
     */
    fun wifiNetwork(ctx: Context): Network? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { n ->
            cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    /** Sockets with Nagle's algorithm off: every input packet leaves immediately. */
    class NoDelaySocketFactory(private val base: SocketFactory) : SocketFactory() {
        private fun Socket.tune() = apply { tcpNoDelay = true }
        override fun createSocket(): Socket = base.createSocket().tune()
        override fun createSocket(host: String?, port: Int): Socket = base.createSocket(host, port).tune()
        override fun createSocket(host: String?, port: Int, la: InetAddress?, lp: Int): Socket = base.createSocket(host, port, la, lp).tune()
        override fun createSocket(host: InetAddress?, port: Int): Socket = base.createSocket(host, port).tune()
        override fun createSocket(a: InetAddress?, port: Int, la: InetAddress?, lp: Int): Socket = base.createSocket(a, port, la, lp).tune()
    }

    fun client(ctx: Context, readTimeoutMs: Long = 0): OkHttpClient {
        val base = wifiNetwork(ctx)?.socketFactory ?: SocketFactory.getDefault()
        return OkHttpClient.Builder()
            .socketFactory(NoDelaySocketFactory(base))
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(3, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    /** "192.168.1.5", "192.168.1.5:8765" or "http://192.168.1.5:8765" -> "http://192.168.1.5:8765"; null if invalid. */
    fun normalizeOrigin(address: String): String? {
        var a = address.trim()
        if (a.isEmpty()) return null
        if (!a.contains("://")) a = "http://$a"
        val u = Uri.parse(a)
        if (u.scheme != "http" || u.host.isNullOrEmpty()) return null
        val port = if (u.port > 0) u.port else DEFAULT_PORT
        return "http://${u.host}:$port"
    }

    fun shortOrigin(origin: String) = origin.removePrefix("http://")

    /**
     * PC address from a scanned QR code or an opened link:
     *  - the CouchPad window's QR / any page of it: "http://192.168.1.23:8765/..."
     *  - the "Open in app" link: "couchpad://connect?o=http%3A%2F%2F192.168.1.23%3A8765"
     * Anything else (other QR codes, https sites) gives null.
     */
    fun originFromLink(text: String): String? {
        val u = runCatching { Uri.parse(text.trim()) }.getOrNull() ?: return null
        return when (u.scheme?.lowercase()) {
            "couchpad" -> if (u.host == "connect") u.getQueryParameter("o")?.let(::normalizeOrigin) else null
            "http" -> if (u.host.isNullOrEmpty()) null else normalizeOrigin("http://${u.host}:${if (u.port > 0) u.port else DEFAULT_PORT}")
            else -> null
        }
    }

    // ---- discovery ----------------------------------------------------------
    data class FoundPc(val origin: String, val name: String, val players: Int, val max: Int)

    /** Asks every PC on the Wi-Fi "are you CouchPad?" (broadcast + each address). Blocking, ~1.6 s. */
    fun discover(ctx: Context): List<FoundPc> {
        val found = LinkedHashMap<String, FoundPc>()
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wm?.createMulticastLock("couchpad-discovery")?.apply { setReferenceCounted(false); acquire() }
        try {
            DatagramSocket().use { sock ->
                wifiNetwork(ctx)?.let { runCatching { it.bindSocket(sock) } }
                sock.broadcast = true
                sock.soTimeout = 250
                val msg = "COUCHPAD_DISCOVER".toByteArray()
                val targets = mutableListOf(InetAddress.getByName("255.255.255.255"))
                val sweep = mutableListOf<InetAddress>()
                for (ni in NetworkInterface.getNetworkInterfaces().toList()) {
                    if (!ni.isUp || ni.isLoopback) continue
                    for (ia in ni.interfaceAddresses) {
                        val bc = ia.broadcast ?: continue                 // IPv4 only
                        targets += bc
                        val prefix = ia.networkPrefixLength.toInt()
                        if (prefix !in 22..30) continue                    // at most 1022 hosts
                        val a = ia.address.address
                        val ip = ((a[0].toInt() and 0xff) shl 24) or ((a[1].toInt() and 0xff) shl 16) or
                            ((a[2].toInt() and 0xff) shl 8) or (a[3].toInt() and 0xff)
                        val mask = -1 shl (32 - prefix)
                        val net = ip and mask
                        for (i in 1 until (mask.inv())) {
                            val h = net or i
                            if (h == ip) continue
                            sweep += InetAddress.getByAddress(byteArrayOf((h ushr 24).toByte(), (h ushr 16).toByte(), (h ushr 8).toByte(), h.toByte()))
                        }
                    }
                }
                val buf = ByteArray(2048)
                val end = System.currentTimeMillis() + 1600
                var tick = 0
                while (System.currentTimeMillis() < end) {
                    if (tick % 3 == 0) targets.forEach { t -> runCatching { sock.send(DatagramPacket(msg, msg.size, t, DISCOVERY_PORT)) } }
                    if (tick == 1) sweep.forEach { t -> runCatching { sock.send(DatagramPacket(msg, msg.size, t, DISCOVERY_PORT)) } }
                    tick++
                    try {
                        val p = DatagramPacket(buf, buf.size)
                        sock.receive(p)
                        val o = JSONObject(String(p.data, 0, p.length))
                        if (o.optString("app") != "couchpad") continue
                        // trust the address the answer came from, not what the packet claims
                        val port = Uri.parse(o.optString("url", "http://x:$DEFAULT_PORT")).port.let { if (it > 0) it else DEFAULT_PORT }
                        val origin = "http://${p.address.hostAddress}:$port"
                        found.getOrPut(origin) {
                            FoundPc(origin, o.optString("name", p.address.hostAddress ?: origin), o.optInt("players"), o.optInt("max", 4))
                        }
                    } catch (_: SocketTimeoutException) {
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { lock?.release() }
        }
        return found.values.toList()
    }

    // ---- layouts saved on the PC (shared by every phone) ---------------------
    fun fetchLayouts(ctx: Context, origin: String): JSONObject? = runCatching {
        client(ctx, 4000).newCall(Request.Builder().url("$origin/api/layouts").build()).execute().use { r ->
            if (r.isSuccessful) JSONObject(r.body?.string() ?: "{}") else null
        }
    }.getOrNull()

    fun saveLayout(ctx: Context, origin: String, layout: Layout): String? = runCatching {
        val body = layout.toJson().toString().toRequestBody("application/json".toMediaType())
        val url = "$origin/api/layouts/" + Uri.encode(layout.name)
        client(ctx, 4000).newCall(Request.Builder().url(url).put(body).build()).execute().use { r ->
            if (r.isSuccessful) null else (r.body?.string() ?: "HTTP ${r.code}")
        }
    }.getOrElse { it.message ?: "Could not reach the PC" }

    fun deleteLayout(ctx: Context, origin: String, name: String): Boolean = runCatching {
        client(ctx, 4000).newCall(Request.Builder().url("$origin/api/layouts/" + Uri.encode(name)).delete().build())
            .execute().use { it.isSuccessful }
    }.getOrDefault(false)
}
