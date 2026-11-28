package com.timetracker.app.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.timetracker.app.data.local.AppLogEntity
import com.timetracker.app.domain.AiEngineMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun LogsSettingsDialog(
    logs: List<AppLogEntity>,
    currentLevel: String,
    currentQuery: String,
    aiEngineMode: AiEngineMode,
    geminiApiKey: String,
    onSelectAiMode: (AiEngineMode) -> Unit,
    onFilterChanged: (String, String) -> Unit,
    onSaveApiKey: (String) -> Unit,
    onClearLogs: () -> Unit,
    onSeedDemo: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var apiKeyDraft by remember(geminiApiKey) { mutableStateOf(geminiApiKey) }
    var searchDraft by remember(currentQuery) { mutableStateOf(currentQuery) }
    val fmt = remember { DateTimeFormatter.ofPattern("HH:mm:ss") }
    val zone = ZoneId.systemDefault()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("AI Engine, Settings & Logs") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("AI Engine (Default: On-Device Nano)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = aiEngineMode == AiEngineMode.ON_DEVICE_NANO,
                        onClick = { onSelectAiMode(AiEngineMode.ON_DEVICE_NANO) },
                        label = { Text("On-Device Nano") }
                    )
                    FilterChip(
                        selected = aiEngineMode == AiEngineMode.CLOUD_FLASH_LITE,
                        onClick = { onSelectAiMode(AiEngineMode.CLOUD_FLASH_LITE) },
                        label = { Text("Cloud Flash-Lite") }
                    )
                }

                Text(
                    text = if (aiEngineMode == AiEngineMode.ON_DEVICE_NANO) {
                        "Uses Samsung S26 on-device Gemini Nano (no API key, free, offline)."
                    } else {
                        "Uses Cloud gemini-3.5-flash-lite (free tier on AI Studio, best multilingual accuracy)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = apiKeyDraft,
                        onValueChange = { apiKeyDraft = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        placeholder = { Text("Optional Gemini API Key") }
                    )
                    Button(onClick = { onSaveApiKey(apiKeyDraft) }) {
                        Text("Save")
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))
                            runCatching { context.startActivity(intent) }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Get Free API Key")
                    }
                    OutlinedButton(
                        onClick = {
                            onSeedDemo()
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Sample Day")
                    }
                }

                HorizontalDivider()

                Text("Queryable App Logs (${logs.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("ALL", "ERROR", "WARN", "INFO").forEach { lvl ->
                        FilterChip(
                            selected = currentLevel == lvl,
                            onClick = { onFilterChanged(lvl, searchDraft) },
                            label = { Text(lvl) }
                        )
                    }
                }
                OutlinedTextField(
                    value = searchDraft,
                    onValueChange = {
                        searchDraft = it
                        onFilterChanged(currentLevel, it)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("Query logs by tag, message, or JSON...") }
                )

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(logs, key = { it.id }) { log ->
                        val lvlColor = when (log.level) {
                            "ERROR" -> Color(0xFFDC2626)
                            "WARN" -> Color(0xFFD97706)
                            else -> MaterialTheme.colorScheme.primary
                        }
                        val ts = Instant.ofEpochMilli(log.timestampEpochMs).atZone(zone).format(fmt)
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text(
                                    text = "[$ts] ${log.level} • ${log.tag}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = lvlColor,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = log.message,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                if (log.metadataJson != "{}") {
                                    Text(
                                        text = log.metadataJson,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
        dismissButton = {
            TextButton(onClick = onClearLogs) { Text("Clear Logs") }
        }
    )
}
