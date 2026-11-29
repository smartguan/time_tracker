package com.timetracker.app.data.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File

/**
 * Local-first NoSQL JSON document store interface for:
 * - `persons.json` (PersonDocument)
 * - `attention_activities.json` (AttentionActivityDocument)
 * - `app_logs.json` (AppLogEntity)
 */
interface AttentionStore {
    // --- Persons ---
    fun observePersons(): Flow<List<PersonDocument>>
    suspend fun getPersons(): List<PersonDocument>
    suspend fun upsertPerson(person: PersonDocument)
    suspend fun deletePersonsByIds(ids: Set<String>)

    // --- Attention Activities ---
    fun observeActivities(): Flow<List<AttentionActivityDocument>>
    fun observeActiveActivities(): Flow<List<AttentionActivityDocument>>
    fun observeRecentCompletedActivities(limit: Int = 50): Flow<List<AttentionActivityDocument>>
    fun observeCompletedActivitiesInRange(fromUtcMs: Long, toUtcMs: Long): Flow<List<AttentionActivityDocument>>
    suspend fun getActivities(): List<AttentionActivityDocument>
    suspend fun getActiveActivities(): List<AttentionActivityDocument>
    suspend fun upsertActivity(activity: AttentionActivityDocument)
    suspend fun deleteActivity(activityId: String)

    // --- Logs ---
    suspend fun insertLog(log: AppLogEntity)
    fun observeLogs(level: String = "ALL", query: String = "", limit: Int = 200): Flow<List<AppLogEntity>>
    suspend fun clearLogs()
}

/**
 * File-backed JSON document store persisting `persons.json`, `attention_activities.json`,
 * and `app_logs.json` atomically in the app's private files directory.
 */
class JsonFileAttentionStore(private val baseDir: File) : AttentionStore {
    private val mutex = Mutex()
    private val personsFile = File(baseDir, "persons.json")
    private val activitiesFile = File(baseDir, "attention_activities.json")
    private val logsFile = File(baseDir, "app_logs.json")

    private val personsFlow = MutableStateFlow<List<PersonDocument>>(loadPersonsSync())
    private val activitiesFlow = MutableStateFlow<List<AttentionActivityDocument>>(loadActivitiesSync())
    private val logsFlow = MutableStateFlow<List<AppLogEntity>>(loadLogsSync())

    private fun loadPersonsSync(): List<PersonDocument> = runCatching {
        if (!personsFile.exists()) return emptyList()
        val arr = JSONArray(personsFile.readText(Charsets.UTF_8))
        (0 until arr.length()).map { PersonDocument.fromJson(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun loadActivitiesSync(): List<AttentionActivityDocument> = runCatching {
        if (!activitiesFile.exists()) return emptyList()
        val arr = JSONArray(activitiesFile.readText(Charsets.UTF_8))
        (0 until arr.length()).map { AttentionActivityDocument.fromJson(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun loadLogsSync(): List<AppLogEntity> = runCatching {
        if (!logsFile.exists()) return emptyList()
        val arr = JSONArray(logsFile.readText(Charsets.UTF_8))
        (0 until arr.length()).map { AppLogEntity.fromJson(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun writeAtomic(file: File, jsonArray: JSONArray) {
        baseDir.mkdirs()
        val tmp = File(baseDir, "${file.name}.tmp")
        tmp.writeText(jsonArray.toString(2), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(jsonArray.toString(2), Charsets.UTF_8)
            tmp.delete()
        }
    }

    override fun observePersons(): Flow<List<PersonDocument>> = personsFlow

    override suspend fun getPersons(): List<PersonDocument> = personsFlow.value

    override suspend fun upsertPerson(person: PersonDocument) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val updated = personsFlow.value.toMutableList()
            val idx = updated.indexOfFirst { it.id == person.id }
            if (idx >= 0) updated[idx] = person else updated.add(person)
            personsFlow.value = updated
            val arr = JSONArray().apply { updated.forEach { put(it.toJson()) } }
            writeAtomic(personsFile, arr)
        }
    }

    override suspend fun deletePersonsByIds(ids: Set<String>) = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext
        mutex.withLock {
            val updated = personsFlow.value.filterNot { it.id in ids }
            if (updated.size != personsFlow.value.size) {
                personsFlow.value = updated
                val arr = JSONArray().apply { updated.forEach { put(it.toJson()) } }
                writeAtomic(personsFile, arr)
            }
        }
    }

    override fun observeActivities(): Flow<List<AttentionActivityDocument>> = activitiesFlow

    override fun observeActiveActivities(): Flow<List<AttentionActivityDocument>> =
        activitiesFlow.map { list -> list.filter { it.isActive }.sortedByDescending { it.startTimestampUtc } }

    override fun observeRecentCompletedActivities(limit: Int): Flow<List<AttentionActivityDocument>> =
        activitiesFlow.map { list ->
            list.filter { !it.isActive }.sortedByDescending { it.startTimestampUtc }.take(limit)
        }

    override fun observeCompletedActivitiesInRange(fromUtcMs: Long, toUtcMs: Long): Flow<List<AttentionActivityDocument>> =
        activitiesFlow.map { list ->
            list.filter { !it.isActive && it.startTimestampUtc in fromUtcMs until toUtcMs }
                .sortedByDescending { it.startTimestampUtc }
        }

    override suspend fun getActivities(): List<AttentionActivityDocument> = activitiesFlow.value

    override suspend fun getActiveActivities(): List<AttentionActivityDocument> =
        activitiesFlow.value.filter { it.isActive }.sortedByDescending { it.startTimestampUtc }

    override suspend fun upsertActivity(activity: AttentionActivityDocument) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val updated = activitiesFlow.value.toMutableList()
            val idx = updated.indexOfFirst { it.id == activity.id }
            if (idx >= 0) updated[idx] = activity else updated.add(activity)
            activitiesFlow.value = updated
            val arr = JSONArray().apply { updated.forEach { put(it.toJson()) } }
            writeAtomic(activitiesFile, arr)
        }
    }

    override suspend fun deleteActivity(activityId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val updated = activitiesFlow.value.filterNot { it.id == activityId }
            if (updated.size != activitiesFlow.value.size) {
                activitiesFlow.value = updated
                val arr = JSONArray().apply { updated.forEach { put(it.toJson()) } }
                writeAtomic(activitiesFile, arr)
            }
        }
    }

    override suspend fun insertLog(log: AppLogEntity) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val updated = (listOf(log) + logsFlow.value).take(500)
            logsFlow.value = updated
            val arr = JSONArray().apply { updated.forEach { put(it.toJson()) } }
            writeAtomic(logsFile, arr)
        }
    }

    override fun observeLogs(level: String, query: String, limit: Int): Flow<List<AppLogEntity>> =
        logsFlow.map { logs ->
            logs.filter { log ->
                (level == "ALL" || log.level.equals(level, ignoreCase = true)) &&
                    (query.isBlank() ||
                        log.message.contains(query, ignoreCase = true) ||
                        log.tag.contains(query, ignoreCase = true) ||
                        log.metadataJson.contains(query, ignoreCase = true))
            }.take(limit)
        }

    override suspend fun clearLogs() = withContext(Dispatchers.IO) {
        mutex.withLock {
            logsFlow.value = emptyList()
            writeAtomic(logsFile, JSONArray())
        }
    }
}

/**
 * Lightweight in-memory AttentionStore for unit tests and offline evals.
 */
class InMemoryAttentionStore : AttentionStore {
    private val personsFlow = MutableStateFlow<List<PersonDocument>>(emptyList())
    private val activitiesFlow = MutableStateFlow<List<AttentionActivityDocument>>(emptyList())
    private val logsFlow = MutableStateFlow<List<AppLogEntity>>(emptyList())

    override fun observePersons(): Flow<List<PersonDocument>> = personsFlow
    override suspend fun getPersons(): List<PersonDocument> = personsFlow.value
    override suspend fun upsertPerson(person: PersonDocument) {
        val updated = personsFlow.value.toMutableList()
        val idx = updated.indexOfFirst { it.id == person.id }
        if (idx >= 0) updated[idx] = person else updated.add(person)
        personsFlow.value = updated
    }
    override suspend fun deletePersonsByIds(ids: Set<String>) {
        personsFlow.value = personsFlow.value.filterNot { it.id in ids }
    }

    override fun observeActivities(): Flow<List<AttentionActivityDocument>> = activitiesFlow
    override fun observeActiveActivities(): Flow<List<AttentionActivityDocument>> =
        activitiesFlow.map { list -> list.filter { it.isActive }.sortedByDescending { it.startTimestampUtc } }
    override fun observeRecentCompletedActivities(limit: Int): Flow<List<AttentionActivityDocument>> =
        activitiesFlow.map { list -> list.filter { !it.isActive }.sortedByDescending { it.startTimestampUtc }.take(limit) }
    override fun observeCompletedActivitiesInRange(fromUtcMs: Long, toUtcMs: Long): Flow<List<AttentionActivityDocument>> =
        activitiesFlow.map { list ->
            list.filter { !it.isActive && it.startTimestampUtc in fromUtcMs until toUtcMs }
                .sortedByDescending { it.startTimestampUtc }
        }
    override suspend fun getActivities(): List<AttentionActivityDocument> = activitiesFlow.value
    override suspend fun getActiveActivities(): List<AttentionActivityDocument> =
        activitiesFlow.value.filter { it.isActive }.sortedByDescending { it.startTimestampUtc }
    override suspend fun upsertActivity(activity: AttentionActivityDocument) {
        val updated = activitiesFlow.value.toMutableList()
        val idx = updated.indexOfFirst { it.id == activity.id }
        if (idx >= 0) updated[idx] = activity else updated.add(activity)
        activitiesFlow.value = updated
    }
    override suspend fun deleteActivity(activityId: String) {
        activitiesFlow.value = activitiesFlow.value.filterNot { it.id == activityId }
    }

    override suspend fun insertLog(log: AppLogEntity) {
        logsFlow.value = (listOf(log) + logsFlow.value).take(500)
    }
    override fun observeLogs(level: String, query: String, limit: Int): Flow<List<AppLogEntity>> =
        logsFlow.map { logs -> logs.take(limit) }
    override suspend fun clearLogs() {
        logsFlow.value = emptyList()
    }
}
