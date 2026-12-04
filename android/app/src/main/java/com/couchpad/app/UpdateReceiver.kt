package com.couchpad.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Installing an update stops the app. If the player was connected (never pressed Disconnect),
 * pick the connection straight back up so the controller doesn't wait for the app to be reopened.
 */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val origin = Prefs(context).activeOrigin
        if (origin.isEmpty()) return
        // Android allows starting a foreground service from this particular broadcast
        runCatching { CouchPadService.start(context, origin) }
            .onFailure { Log.w("CouchPad", "could not resume after update", it) }
    }
}
