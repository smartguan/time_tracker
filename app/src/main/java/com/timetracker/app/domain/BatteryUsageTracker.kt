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
import kotlin.math.abs

/**
 * Tracks real foreground battery consumption for Attention Tracker using Android's BatteryManager:
 * 1. Exact `BATTERY_PROPERTY_CHARGE_COUNTER` delta (µAh) when the fuel gauge steps down.
 * 2. Fine-grained fallback using `BATTERY_PROPERTY_CURRENT_NOW` / `BATTERY_PROPERTY_CURRENT_AVERAGE`
 *    integrated over the foreground session duration for short sessions where Samsung's fuel gauge
 *    has not stepped yet.
 * 3. `BATTERY_PROPERTY_CAPACITY` (%) fallback if neither counter nor current is reported.
 */
class BatteryUsageTracker(
    private val context: Context,
    private val store: AttentionStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var sessionStartUtc: Long = 0L
    private var startChargeCounterUah: Int = Int.MIN_VALUE
    private var startCapacityPct: Int = Int.MIN_VALUE
    private var startCurrentUa: Int = 0
    private var wasChargingAtStart: Boolean = false

    fun onForegroundStart() {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return
        sessionStartUtc = System.currentTimeMillis()
        startChargeCounterUah = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        startCapacityPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        startCurrentUa = readCurrentUa(bm)
        wasChargingAtStart = isCharging()
    }

    /**
     * Flushes the current foreground segment into `battery_metrics.json` and immediately
     * starts a fresh segment so Settings displays live usage without needing to background the app.
     */
    fun checkpointNow() {
        flushSegment(restartSession = true)
    }

    fun onForegroundEnd() {
        flushSegment(restartSession = false)
    }

    private fun flushSegment(restartSession: Boolean) {
        val startMs = sessionStartUtc
        if (startMs <= 0L) {
            if (restartSession) onForegroundStart()
            return
        }
        sessionStartUtc = 0L

        val endMs = System.currentTimeMillis()
        val durationMs = endMs - startMs
        if (durationMs < 1_000L) {
            if (restartSession) onForegroundStart()
            return
        }

        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        if (bm == null) {
            if (restartSession) onForegroundStart()
            return
        }

        val chargingNow = isCharging()
        val endChargeCounterUah = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val endCapacityPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val endCurrentUa = readCurrentUa(bm)

        if (!wasChargingAtStart && !chargingNow) {
            val fullCapacityUah = if (startChargeCounterUah > 0 && startCapacityPct in 1..100) {
                startChargeCounterUah.toDouble() / (startCapacityPct / 100.0)
            } else {
                5_000_000.0 // 5000 mAh fallback (Galaxy S26 class battery)
            }
            val fullCapacityMah = fullCapacityUah / 1000.0

            var deltaMah = 0.0
            var deltaPct = 0.0

            if (startChargeCounterUah > 0 && endChargeCounterUah > 0 && startChargeCounterUah > endChargeCounterUah) {
                // Method 1: Direct fuel-gauge charge counter delta
                val diffUah = (startChargeCounterUah - endChargeCounterUah).toDouble()
                deltaMah = diffUah / 1000.0
                deltaPct = ((diffUah / fullCapacityUah) * 100.0).coerceIn(0.0, 100.0)
            } else if (startCapacityPct in 1..100 && endCapacityPct in 0..100 && startCapacityPct > endCapacityPct) {
                // Method 2: Coarse integer % drop
                deltaPct = (startCapacityPct - endCapacityPct).toDouble()
                deltaMah = (deltaPct / 100.0) * fullCapacityMah
            } else {
                // Method 3: Fine-grained current integration (handles short 2s-30s sessions on Samsung)
                val samplesUa = listOf(startCurrentUa, endCurrentUa).map { abs(it) }.filter { it > 0 }
                val avgCurrentMa = if (samplesUa.isNotEmpty()) {
                    // Some devices report µA (e.g. 350_000), others report mA (e.g. 350).
                    val rawAvg = samplesUa.average()
                    if (rawAvg > 10_000.0) rawAvg / 1000.0 else rawAvg
                } else {
                    250.0 // conservative 250 mA active-screen fallback if sensor unavailable
                }
                val durationHours = durationMs / 3_600_000.0
                deltaMah = (avgCurrentMa * durationHours).coerceIn(0.0, fullCapacityMah)
                deltaPct = ((deltaMah / fullCapacityMah) * 100.0).coerceIn(0.0, 100.0)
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

        if (restartSession) {
            onForegroundStart()
        }
    }

    private fun readCurrentUa(bm: BatteryManager): Int {
        val now = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        if (now != 0 && now != Int.MIN_VALUE) return now
        val avg = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
        return if (avg != Int.MIN_VALUE) avg else 0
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
