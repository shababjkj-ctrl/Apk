package com.taalaguard.applock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Opens MainActivity when the secret dialer code *#*#2580#*#* is entered.
 * Works on most stock Android dialers (and many OEM ones).
 */
class SecretCodeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != "android.provider.Telephony.SECRET_CODE") return

        val open = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        context.startActivity(open)
    }
}
