package com.timetracker.app.data.backup

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class DriveBackupMetadata(
    val fileId: String,
    val sizeBytes: Long,
    val modifiedTimeIso: String
)

/**
 * Lightweight Google Drive REST API v3 client targeting the user's private, hidden
 * `appDataFolder` (`https://www.googleapis.com/auth/drive.appdata`).
 * Zero developer access: backups live strictly inside the user's own Google Drive.
 */
class GoogleDriveBackupClient {

    companion object {
        const val DRIVE_APPDATA_SCOPE = "https://www.googleapis.com/auth/drive.appdata"
        const val BACKUP_FILE_NAME = "attention_tracker_backup.zip"
    }

    suspend fun uploadBackup(accessToken: String, zipBytes: ByteArray): Result<DriveBackupMetadata> = withContext(Dispatchers.IO) {
        runCatching {
            val existingId = findExistingBackupFileId(accessToken)
            if (existingId != null) {
                patchBackupMedia(accessToken, existingId, zipBytes)
            } else {
                createBackupMultipart(accessToken, zipBytes)
            }
        }
    }

    suspend fun downloadLatestBackup(accessToken: String): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val existingId = findExistingBackupFileId(accessToken)
                ?: throw IllegalStateException("No Attention Tracker backup found in your Google Drive yet.")
            val url = URL("https://www.googleapis.com/drive/v3/files/$existingId?alt=media")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $accessToken")
                connectTimeout = 15_000
                readTimeout = 30_000
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw IllegalStateException("Google Drive download failed (HTTP $code): ${err.take(250)}")
            }
            conn.inputStream.use { it.readBytes() }
        }
    }

    private fun findExistingBackupFileId(accessToken: String): String? {
        val query = URLEncoder.encode("name='$BACKUP_FILE_NAME' and trashed=false", "UTF-8")
        val url = URL("https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&q=$query&fields=files(id,name,modifiedTime,size)&pageSize=5")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $accessToken")
            connectTimeout = 15_000
            readTimeout = 20_000
        }
        val code = conn.responseCode
        val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            throw IllegalStateException("Google Drive query failed (HTTP $code): ${body.take(250)}")
        }
        val files = JSONObject(body).optJSONArray("files") ?: return null
        if (files.length() == 0) return null
        return files.getJSONObject(0).optString("id").takeIf { it.isNotBlank() }
    }

    private fun patchBackupMedia(accessToken: String, fileId: String, zipBytes: ByteArray): DriveBackupMetadata {
        val url = URL("https://www.googleapis.com/upload/drive/v3/files/$fileId?uploadType=media&fields=id,modifiedTime,size")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "PATCH"
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", "application/zip")
            connectTimeout = 15_000
            readTimeout = 30_000
            doOutput = true
        }
        conn.outputStream.use { it.write(zipBytes) }
        val code = conn.responseCode
        val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            throw IllegalStateException("Google Drive upload failed (HTTP $code): ${body.take(250)}")
        }
        val json = JSONObject(body)
        return DriveBackupMetadata(
            fileId = json.optString("id", fileId),
            sizeBytes = json.optLong("size", zipBytes.size.toLong()),
            modifiedTimeIso = json.optString("modifiedTime", "")
        )
    }

    private fun createBackupMultipart(accessToken: String, zipBytes: ByteArray): DriveBackupMetadata {
        val boundary = "attention_tracker_boundary_${System.currentTimeMillis()}"
        val metadataJson = JSONObject().apply {
            put("name", BACKUP_FILE_NAME)
            put("parents", JSONArray().put("appDataFolder"))
        }.toString()

        val payload = ByteArrayOutputStream().apply {
            write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
            write("Content-Type: application/json; charset=UTF-8\r\n\r\n".toByteArray(Charsets.UTF_8))
            write(metadataJson.toByteArray(Charsets.UTF_8))
            write("\r\n--$boundary\r\n".toByteArray(Charsets.UTF_8))
            write("Content-Type: application/zip\r\n\r\n".toByteArray(Charsets.UTF_8))
            write(zipBytes)
            write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        }.toByteArray()

        val url = URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id,modifiedTime,size")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
            connectTimeout = 15_000
            readTimeout = 30_000
            doOutput = true
        }
        conn.outputStream.use { it.write(payload) }
        val code = conn.responseCode
        val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            throw IllegalStateException("Google Drive create failed (HTTP $code): ${body.take(250)}")
        }
        val json = JSONObject(body)
        return DriveBackupMetadata(
            fileId = json.optString("id", ""),
            sizeBytes = json.optLong("size", zipBytes.size.toLong()),
            modifiedTimeIso = json.optString("modifiedTime", "")
        )
    }
}
