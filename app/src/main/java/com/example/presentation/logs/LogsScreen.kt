package com.example.presentation.logs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.LogEntry
import com.example.domain.model.LogLevel
import com.example.presentation.components.EmptyStateCard
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.StatusConnected
import com.example.ui.theme.StatusConnecting
import com.example.ui.theme.StatusError
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(viewModel: LogsViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(viewModel.exportText().toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(context, "Logs exported", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(context, "Export failed: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    LaunchedEffect(uiState.entries.size, uiState.paused) {
        if (!uiState.paused && uiState.entries.isNotEmpty()) {
            listState.scrollToItem(uiState.entries.lastIndex)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                title = {
                    Column {
                        Text(text = "Logs", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = if (uiState.paused) "Paused • ${uiState.entries.size} entries" else "Live • ${uiState.entries.size} entries",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (uiState.paused) StatusConnecting else StatusConnected
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = viewModel::togglePaused,
                        modifier = Modifier.testTag("logs_pause_button")
                    ) {
                        Icon(
                            imageVector = if (uiState.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = if (uiState.paused) "Resume logs" else "Pause logs"
                        )
                    }
                    IconButton(
                        onClick = {
                            val text = viewModel.exportText()
                            if (text.isBlank()) {
                                Toast.makeText(context, "No logs to copy", Toast.LENGTH_SHORT).show()
                            } else {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("Xenox Proxy Logs", text))
                                Toast.makeText(context, "Copied logs to clipboard", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.testTag("logs_copy_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = stringResource(R.string.cd_copy_logs)
                        )
                    }
                    IconButton(
                        onClick = {
                            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                            exportLauncher.launch("xenox_proxy_logs_$stamp.txt")
                        },
                        modifier = Modifier.testTag("logs_export_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SaveAlt,
                            contentDescription = stringResource(R.string.cd_export_logs)
                        )
                    }
                    IconButton(
                        onClick = viewModel::clearLogs,
                        modifier = Modifier.testTag("logs_clear_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = stringResource(R.string.cd_clear_logs)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 820.dp)
            ) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        FilterChip(
                            selected = uiState.selectedLevel == null,
                            onClick = { viewModel.setFilterLevel(null) },
                            label = { Text("ALL") }
                        )
                    }
                    items(LogLevel.entries) { level ->
                        FilterChip(
                            selected = uiState.selectedLevel == level,
                            onClick = { viewModel.setFilterLevel(level) },
                            label = { Text(level.tag) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                if (uiState.entries.isEmpty()) {
                    Box(modifier = Modifier.padding(16.dp)) {
                        EmptyStateCard(
                            icon = Icons.Rounded.Terminal,
                            title = "No connection logs yet",
                            subtitle = "Connection events, DNS routing, and test results appear here in real time. Passwords are always redacted."
                        )
                    }
                } else {
                    Surface(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(
                                items = uiState.entries,
                                key = { it.id },
                                contentType = { "log_row" }
                            ) { entry ->
                                LogEntryRow(entry = entry, timeFormatter = timeFormatter)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogEntryRow(
    entry: LogEntry,
    timeFormatter: SimpleDateFormat
) {
    val levelColor = when (entry.level) {
        LogLevel.ERROR -> StatusError
        LogLevel.WARN -> StatusConnecting
        LogLevel.INFO -> MaterialTheme.colorScheme.primary
        LogLevel.DEBUG -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val formattedTime = remember(entry.id, entry.timestampMillis) {
        timeFormatter.format(Date(entry.timestampMillis))
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = formattedTime,
            fontFamily = JetBrainsMonoFontFamily,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = entry.level.tag,
            fontFamily = JetBrainsMonoFontFamily,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = levelColor,
            modifier = Modifier.width(36.dp)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = "[${entry.source}] ${entry.message}",
            fontFamily = JetBrainsMonoFontFamily,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}
