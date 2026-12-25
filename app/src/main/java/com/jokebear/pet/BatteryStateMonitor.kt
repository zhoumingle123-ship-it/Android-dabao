package com.jokebear.pet

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

data class BatterySnapshot(
    val levelPercent: Int,
    val isCharging: Boolean
) {
    val isLowBattery: Boolean get() = !isCharging && levelPercent in 1..20
}

class BatteryStateMonitor(
    private val context: Context,
    private val onChanged: (BatterySnapshot) -> Unit
) {
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val snapshot = readSnapshot(intent) ?: return
            onChanged(snapshot)
        }
    }

    fun start() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        val sticky = context.registerReceiver(receiver, filter)
        registered = true
        readSnapshot(sticky)?.let(onChanged)
    }

    fun stop() {
        if (!registered) return
        runCatching { context.unregisterReceiver(receiver) }
        registered = false
    }

    private fun readSnapshot(intent: Intent?): BatterySnapshot? {
        if (intent == null) return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            intent.action == Intent.ACTION_POWER_CONNECTED
        val pct = if (level >= 0 && scale > 0) (level * 100 / scale) else 100
        return BatterySnapshot(levelPercent = pct, isCharging = isCharging)
    }
}
