package com.timetracker.app.domain

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.timetracker.app.data.local.AttentionStore
import com.timetracker.app.data.local.BatteryUsageSampleDocument
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * Tracks real foreground battery consumption for Attention Tracker using Android's BatteryManager
 * (`BATTERY_PROPERTY_CHARGE_COUNTER` in microamp-hours and `BATTERY_PROPERTY_CAPACITY` in %).
 * Samples are recorded when the app transitions from foreground (`onResume`) to background (`onPause`)
 * while the device is discharging.
 */
class BatteryUsageTracker(
    private val context: Context,
    private val store: AttentionStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var sessionStartUtc: Long = 0L
    private var startChargeCounterUah: Int = Int.MIN_VALUE
    private var startCapacityPct: Int = Int.MIN_VALUE
    private var wasChargingAtStart: Boolean = false

    fun onForegroundStart() {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return
        sessionStartUtc = System.currentTimeMillis()
        startChargeCounterUah = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        startCapacityPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        wasChargingAtStart = isCharging()
    }

    fun onForegroundEnd() {
        val startMs = sessionStartUtc
        if (startMs <= 0L) return
        sessionStartUtc = 0L

        val endMs = System.currentTimeMillis()
        if (endMs - startMs < 2_000L) return // ignore sub-2s transient pauses
        if (wasChargingAtStart || isCharging()) return

        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return
        val endChargeCounterUah = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val endCapacityPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

        var deltaMah = 0.0
        var deltaPct = 0.0

        if (startChargeCounterUah > 0 && endChargeCounterUah > 0 && startChargeCounterUah > endChargeCounterUah) {
            val diffUah = (startChargeCounterUah - endChargeCounterUah).toDouble()
            deltaMah = diffUah / 1000.0
            // Infer full battery capacity from current charge counter & capacity % for fine-grained % delta
            val fullCapacityUah = if (startCapacityPct in 1..100) {
                startChargeCounterUah.toDouble() / (startCapacityPct / 100.0)
            } else {
                5_000_000.0 // 5000 mAh fallback (e.g., Galaxy S26 class battery)
            }
            deltaPct = ((diffUah / fullCapacityUah) * 100.0).coerceIn(0.0, 100.0)
        } else if (startCapacityPct in 1..100 && endCapacityPct in 0..100 && startCapacityPct > endCapacityPct) {
            deltaPct = (startCapacityPct - endCapacityPct).toDouble()
            deltaMah = deltaPct * 50.0 // ~50 mAh per 1% on 5000 mAh cell
        }

        if (deltaPct > 0.0 || deltaMah > 0.0) {
            val sample = BatteryUsageSampleDocument(
                dateIso = LocalDate.now().toString(),
                startTimestampUtc = startMs,
                endTimestampUtc = endMs,
                deltaPercent = deltaPct,
                deltaMah = deltaMah
            )
            scope.launch {
                runCatching { store.insertBatterySample(sample) }
            }
        }
    }

    private fun isCharging(): Boolean {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return false
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        return status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
    }
}
