package com.timetracker.app

import android.app.Application
import com.timetracker.app.data.local.AppDatabase
import com.timetracker.app.domain.LlmSemanticEngine
import com.timetracker.app.domain.RecommendationEngine
import com.timetracker.app.logging.AppLogger

class TimeTrackerApp : Application() {
    lateinit var database: AppDatabase
        private set
    lateinit var logger: AppLogger
        private set
    lateinit var semanticEngine: LlmSemanticEngine
        private set
    lateinit var recommendationEngine: RecommendationEngine
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        logger = AppLogger(database.dao())
        semanticEngine = LlmSemanticEngine(database.dao(), com.timetracker.app.domain.HybridLlmTransport(logger), logger)
        recommendationEngine = RecommendationEngine(logger)
        logger.info("App", "Application started", mapOf("version" to BuildConfig.VERSION_NAME))
    }
}
