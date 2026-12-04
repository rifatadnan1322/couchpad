package com.couchpad.app

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom

/** Everything the app remembers on the phone. */
class Prefs(ctx: Context) {
    private val p: SharedPreferences = ctx.applicationContext.getSharedPreferences("couchpad", Context.MODE_PRIVATE)

    /** Stable id for this phone, so the PC gives it the same controller back after a reconnect. */
    val clientId: String
        get() = p.getString("clientId", null) ?: run {
            val bytes = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val id = "app" + bytes.joinToString("") { "%02x".format(it) }
            p.edit().putString("clientId", id).apply()
            id
        }

    var name: String
        get() = p.getString("name", "") ?: ""
        set(v) = p.edit().putString("name", v).apply()

    /** Last PC used, e.g. http://192.168.1.23:8765 */
    var lastOrigin: String
        get() = p.getString("lastOrigin", "") ?: ""
        set(v) = p.edit().putString("lastOrigin", v).apply()

    /** Set while connected; cleared only by pressing Disconnect. Lets the service resume after a restart. */
    var activeOrigin: String
        get() = p.getString("activeOrigin", "") ?: ""
        set(v) = p.edit().putString("activeOrigin", v).apply()

    var layoutId: String
        get() = p.getString("layoutId", "p:party") ?: "p:party"
        set(v) = p.edit().putString("layoutId", v).apply()

    /** Copy of the layouts saved on the PC, for showing the right layout before the PC answers. */
    var customLayoutsJson: String
        get() = p.getString("customLayouts", "{}") ?: "{}"
        set(v) = p.edit().putString("customLayouts", v).apply()

    // ---- feel ---------------------------------------------------------------
    var deadZone: Float
        get() = p.getFloat("dz", 0.12f)
        set(v) = p.edit().putFloat("dz", v).apply()
    var fullTilt: Float
        get() = p.getFloat("ft", 0.85f)
        set(v) = p.edit().putFloat("ft", v).apply()
    var opacity: Float
        get() = p.getFloat("op", 0.92f)
        set(v) = p.edit().putFloat("op", v).apply()
    var follow: Boolean
        get() = p.getBoolean("follow", true)
        set(v) = p.edit().putBoolean("follow", v).apply()

    // ---- haptics ------------------------------------------------------------
    /** 0 = off .. 1 = strongest */
    var hapticStrength: Float
        get() = p.getFloat("hap", 0.8f)
        set(v) = p.edit().putFloat("hap", v).apply()
    var releaseClick: Boolean
        get() = p.getBoolean("hapRelease", true)
        set(v) = p.edit().putBoolean("hapRelease", v).apply()
    var stickBump: Boolean
        get() = p.getBoolean("hapBump", true)
        set(v) = p.edit().putBoolean("hapBump", v).apply()
    var rumble: Boolean
        get() = p.getBoolean("rumble", true)
        set(v) = p.edit().putBoolean("rumble", v).apply()
    var rumbleStrength: Float
        get() = p.getFloat("rumbleStrength", 1f)
        set(v) = p.edit().putFloat("rumbleStrength", v).apply()
}
