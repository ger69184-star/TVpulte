package com.tvpulte.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Журнал диагностики: последние действия и ответы телевизора.
 * Показывается в Настройках — по нему сразу видно, где именно
 * сломалось сопряжение с конкретным ТВ.
 */
object AppLog {
    private const val MAX_LINES = 300
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    @Synchronized
    fun add(message: String) {
        val line = "${timeFormat.format(Date())}  $message"
        val next = (_lines.value + line).takeLast(MAX_LINES)
        _lines.value = next
    }

    fun clear() {
        _lines.value = emptyList()
    }
}
