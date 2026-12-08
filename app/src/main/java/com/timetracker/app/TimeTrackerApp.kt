package com.timetracker.app

import android.app.Application
import com.timetracker.app.data.local.AttentionStore
import com.timetracker.app.data.local.JsonFileAttentionStore
import com.timetracker.app.domain.LlmSemanticEngine
import com.timetracker.app.domain.RecommendationEngine
import com.timetracker.app.logging.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

class TimeTrackerApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    lateinit var store: AttentionStore
        private set
    lateinit var logger: AppLogger
        private set
    lateinit var semanticEngine: LlmSemanticEngine
        private set
    lateinit var recommendationEngine: RecommendationEngine
        private set
    lateinit var batteryUsageTracker: com.timetracker.app.domain.BatteryUsageTracker
        private set

    override fun onCreate() {
        super.onCreate()
        store = JsonFileAttentionStore(File(filesDir, "nosql"))
        logger = AppLogger(store)
        semanticEngine = LlmSemanticEngine(store, com.timetracker.app.domain.HybridLlmTransport(logger), logger)
        recommendationEngine = RecommendationEngine(logger)
        batteryUsageTracker = com.timetracker.app.domain.BatteryUsageTracker(this, store)
        com.timetracker.app.notifications.ForgottenTimerManager.ensureChannel(this)
        com.timetracker.app.notifications.LiveActivityNotificationManager.ensureChannel(this)
        com.timetracker.app.notifications.LiveActivityNotificationManager.sync(this)
        logger.info("App", "Application started (NoSQL JSON store)", mapOf("version" to BuildConfig.VERSION_NAME))
    }
}
