package com.timetracker.app

import android.app.Application
import com.timetracker.app.data.local.AppDatabase
import com.timetracker.app.domain.ActivityTreeCategorizer
import com.timetracker.app.domain.RecommendationEngine
import com.timetracker.app.domain.VoiceInputParser
import com.timetracker.app.logging.AppLogger

class TimeTrackerApp : Application() {
    lateinit var database: AppDatabase
        private set
    lateinit var logger: AppLogger
        private set
    lateinit var voiceParser: VoiceInputParser
        private set
    lateinit var categorizer: ActivityTreeCategorizer
        private set
    lateinit var recommendationEngine: RecommendationEngine
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        logger = AppLogger(database.dao())
        voiceParser = VoiceInputParser(logger)
        categorizer = ActivityTreeCategorizer(database.dao(), logger)
        recommendationEngine = RecommendationEngine(logger)
        logger.info("App", "Application started", mapOf("version" to BuildConfig.VERSION_NAME))
    }
}
