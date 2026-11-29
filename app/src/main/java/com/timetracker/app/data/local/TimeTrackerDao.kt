package com.timetracker.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface TimeTrackerDao {
    // --- Activity Tree Nodes ---
    @Query("SELECT * FROM activity_nodes ORDER BY parentId ASC, canonicalName ASC")
    fun observeAllNodes(): Flow<List<ActivityNodeEntity>>

    @Query("SELECT * FROM activity_nodes ORDER BY parentId ASC, canonicalName ASC")
    suspend fun getAllNodes(): List<ActivityNodeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNode(node: ActivityNodeEntity): Long

    @Update
    suspend fun updateNode(node: ActivityNodeEntity)

    @Query("SELECT DISTINCT nodeId FROM time_entries")
    suspend fun getReferencedNodeIds(): List<Long>

    @Query("DELETE FROM activity_nodes WHERE id IN (:nodeIds)")
    suspend fun deleteNodesByIds(nodeIds: List<Long>)

    // --- Time Entries ---
    @Query("SELECT * FROM time_entries WHERE endEpochMs IS NULL ORDER BY startEpochMs DESC")
    fun observeActiveEntries(): Flow<List<TimeEntryEntity>>

    @Query("SELECT * FROM time_entries WHERE endEpochMs IS NULL ORDER BY startEpochMs DESC")
    suspend fun getActiveEntries(): List<TimeEntryEntity>

    @Query("UPDATE time_entries SET endEpochMs = :endEpochMs, rawTranscript = :updatedTranscript, debugTraceJson = :updatedDebugTraceJson WHERE id = :entryId")
    suspend fun completeEntry(entryId: Long, endEpochMs: Long, updatedTranscript: String, updatedDebugTraceJson: String = "{}")

    @Query("UPDATE time_entries SET nodeId = :newNodeId WHERE id = :entryId")
    suspend fun updateEntryNode(entryId: Long, newNodeId: Long)

    @Query(
        """
        SELECT * FROM time_entries
        WHERE endEpochMs IS NOT NULL AND startEpochMs >= :fromEpochMs AND startEpochMs < :toEpochMs
        ORDER BY startEpochMs DESC
        """
    )
    fun observeEntriesInRange(fromEpochMs: Long, toEpochMs: Long): Flow<List<TimeEntryEntity>>

    @Query(
        """
        SELECT * FROM time_entries
        WHERE endEpochMs IS NOT NULL AND startEpochMs >= :fromEpochMs AND startEpochMs < :toEpochMs
        ORDER BY startEpochMs ASC
        """
    )
    suspend fun getEntriesInRange(fromEpochMs: Long, toEpochMs: Long): List<TimeEntryEntity>

    @Query("SELECT * FROM time_entries WHERE endEpochMs IS NOT NULL ORDER BY startEpochMs DESC LIMIT :limit")
    fun observeRecentEntries(limit: Int = 50): Flow<List<TimeEntryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntry(entry: TimeEntryEntity): Long

    @Query("DELETE FROM time_entries WHERE id = :entryId")
    suspend fun deleteEntry(entryId: Long)

    // --- Structured Queryable Logs ---
    @Insert
    suspend fun insertLog(log: AppLogEntity): Long

    @Query(
        """
        SELECT * FROM app_logs
        WHERE (:level = 'ALL' OR level = :level)
          AND (:query = '' OR message LIKE '%' || :query || '%' OR tag LIKE '%' || :query || '%' OR metadataJson LIKE '%' || :query || '%')
        ORDER BY timestampEpochMs DESC
        LIMIT :limit
        """
    )
    fun observeLogs(level: String = "ALL", query: String = "", limit: Int = 200): Flow<List<AppLogEntity>>

    @Query("DELETE FROM app_logs")
    suspend fun clearLogs()
}
