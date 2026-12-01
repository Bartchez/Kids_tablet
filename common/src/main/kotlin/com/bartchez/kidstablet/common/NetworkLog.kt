package com.bartchez.kidstablet.common

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object NetworkLog {
    private const val MAX_ENTRIES = 120
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _entries = MutableStateFlow<List<String>>(emptyList())
    val entries: StateFlow<List<String>> = _entries.asStateFlow()

    @Synchronized
    fun log(tag: String, message: String) {
        val ts = timeFormat.format(Date())
        val line = "[$ts] $tag: $message"
        val current = _entries.value
        val updated = if (current.size >= MAX_ENTRIES) {
            current.drop(current.size - MAX_ENTRIES + 1) + line
        } else {
            current + line
        }
        _entries.value = updated
    }

    @Synchronized
    fun clear() {
        _entries.value = emptyList()
    }
}
