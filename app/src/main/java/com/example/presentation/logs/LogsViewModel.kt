package com.example.presentation.logs

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.LogEntry
import com.example.domain.model.LogLevel
import com.example.domain.repository.LogRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class LogsUiState(
    val entries: List<LogEntry> = emptyList(),
    val selectedLevel: LogLevel? = null,
    val paused: Boolean = false
)

@HiltViewModel
class LogsViewModel @Inject constructor(
    private val logRepository: LogRepository
) : ViewModel() {

    private val selectedLevel = MutableStateFlow<LogLevel?>(null)
    private val paused = MutableStateFlow(false)
    private val frozenEntries = MutableStateFlow<List<LogEntry>>(emptyList())

    val uiState: StateFlow<LogsUiState> = combine(
        logRepository.logs,
        selectedLevel,
        paused,
        frozenEntries
    ) { live, level, isPaused, frozen ->
        val source = if (isPaused) frozen else live
        val filtered = if (level == null) source else source.filter { it.level == level }
        LogsUiState(
            entries = filtered,
            selectedLevel = level,
            paused = isPaused
        )
    }.flowOn(Dispatchers.Default).stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = LogsUiState()
    )

    fun setFilterLevel(level: LogLevel?) {
        selectedLevel.value = level
    }

    fun togglePaused() {
        val next = !paused.value
        if (next) {
            frozenEntries.value = logRepository.logs.value
        }
        paused.value = next
    }

    fun clearLogs() {
        logRepository.clear()
        frozenEntries.value = emptyList()
    }

    fun exportText(): String = logRepository.exportAsText()
}
