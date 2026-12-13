package com.dallay.onyx.engine

import kotlin.time.Clock
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime

class TemplateProcessor(
    private val clock: Clock = Clock.System,
    private val timeZone: TimeZone? = null,
) {
    fun expand(template: String, title: String, config: TemplatesConfig): String {
        val localTimeZone = timeZone ?: TimeZone.currentSystemDefault()
        val dateTime = clock.now().toLocalDateTime(localTimeZone)
        return PLACEHOLDER.replace(template) { match ->
            expandPlaceholder(match = match, title = title, config = config, dateTime = dateTime)
        }
    }

    private fun expandPlaceholder(
        match: MatchResult,
        title: String,
        config: TemplatesConfig,
        dateTime: LocalDateTime,
    ): String {
        val placeholder = match.groupValues[1]
        return when {
            placeholder == "title" -> title
            placeholder == "date" -> format(dateTime, config.dateFormat)
            placeholder == "time" -> format(dateTime, config.timeFormat)
            placeholder.startsWith("date:") && placeholder.length > 5 ->
                format(dateTime, placeholder.substring(5))
            placeholder.startsWith("time:") && placeholder.length > 5 ->
                format(dateTime, placeholder.substring(5))
            else -> match.value
        }
    }

    private fun format(dateTime: LocalDateTime, pattern: String): String = buildString {
        var index = 0
        while (index < pattern.length) {
            if (pattern[index] == '[') {
                val closingBracket = pattern.indexOf(']', startIndex = index + 1)
                if (closingBracket >= 0) {
                    append(pattern, index + 1, closingBracket)
                    index = closingBracket + 1
                    continue
                }
            }
            val token = FORMAT_TOKENS.firstOrNull { pattern.startsWith(it, index) }
            if (token == null) {
                append(pattern[index])
                index++
            } else {
                append(tokenValue(dateTime, token))
                index += token.length
            }
        }
    }

    private fun tokenValue(dateTime: LocalDateTime, token: String): String {
        val hour12 = (dateTime.hour % 12).let { if (it == 0) 12 else it }
        return when (token) {
            "YYYY" -> dateTime.year.toString().padStart(4, '0')
            "YY" -> (dateTime.year % 100).toString().padStart(2, '0')
            "MM" -> dateTime.month.number.toString().padStart(2, '0')
            "M" -> dateTime.month.number.toString()
            "DD" -> dateTime.day.toString().padStart(2, '0')
            "D" -> dateTime.day.toString()
            "HH" -> dateTime.hour.toString().padStart(2, '0')
            "H" -> dateTime.hour.toString()
            "hh" -> hour12.toString().padStart(2, '0')
            "h" -> hour12.toString()
            "mm" -> dateTime.minute.toString().padStart(2, '0')
            "m" -> dateTime.minute.toString()
            "ss" -> dateTime.second.toString().padStart(2, '0')
            "s" -> dateTime.second.toString()
            "A" -> if (dateTime.hour < 12) "AM" else "PM"
            "a" -> if (dateTime.hour < 12) "am" else "pm"
            else -> error("Unknown template format token: $token")
        }
    }

    private companion object {
        val PLACEHOLDER = Regex("\\{\\{([^{}]*)}}")
        val FORMAT_TOKENS =
            listOf("YYYY", "YY", "MM", "M", "DD", "D", "HH", "H", "hh", "h", "mm", "m", "ss", "s", "A", "a")
                .sortedByDescending(String::length)
    }
}