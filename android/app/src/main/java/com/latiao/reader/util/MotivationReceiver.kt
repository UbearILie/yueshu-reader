package com.latiao.reader.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 劝学闹钟接收器：收到 tick 后调用协调器判定，命中才发通知。 */
class MotivationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!MotivationAlarm.isTickIntent(intent)) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                MotivationManager.maybeNudge()
            } finally {
                pending.finish()
            }
        }
    }
}
