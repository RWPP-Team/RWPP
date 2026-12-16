/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.map

import java.text.DateFormatSymbols
import java.text.Normalizer
import java.time.LocalDateTime
import java.time.Month
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.*

class Replay(
    val id: Int,
    val name: String,
    private val displayNameProvider: (() -> String)? = null,
) {
    /** Filename timestamp used for matching old recordings that lack native metadata. */
    val timestampMillis: Long? = parseReplayTimestampMillis(name)

    fun displayName(): String = displayNameProvider?.invoke() ?: name
}

private val parenthesizedGroupRegex = Regex("""\(([^()]+)\)""")
private val isoDateTimeRegex = Regex(
    """^(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})(?:[T\s_]+(\d{1,2})[.:_-](\d{1,2})(?:[.:_-](\d{1,2}))?(?:\s*([AaPp][Mm]))?)?$"""
)
private val numericDmyRegex = Regex(
    """^(\d{1,2})[-/.](\d{1,2})[-/.](\d{4})(?:[\s_]+(\d{1,2})[.:_-](\d{1,2})(?:[.:_-](\d{1,2}))?(?:\s*([AaPp][Mm]))?)?$"""
)
private val dayMonthYearRegex = Regex(
    """^(\d{1,2})[.\s,/-]+([^\d\s,]+|\d{1,2}[月월])[.\s,/-]+(\d{4})(?:[\s_]+(\d{1,2})[.:_-](\d{1,2})(?:[.:_-](\d{1,2}))?(?:\s*([AaPp][Mm]))?)?$"""
)
private val monthDayYearRegex = Regex(
    """^([^\d\s,]+|\d{1,2}[月월])[.\s,/-]+(\d{1,2})[.\s,/-]+(\d{4})(?:[\s_]+(\d{1,2})[.:_-](\d{1,2})(?:[.:_-](\d{1,2}))?(?:\s*([AaPp][Mm]))?)?$"""
)
private val yearMonthDayTextRegex = Regex(
    """^(\d{4})年?[\s,/-]+([^\d\s,]+|\d{1,2}[月월])[\s,/-]+(\d{1,2})日?(?:[\s_]+(\d{1,2})[.:_-](\d{1,2})(?:[.:_-](\d{1,2}))?(?:\s*([AaPp][Mm]))?)?$"""
)
private val numericMonthTokenRegex = Regex("""^(\d{1,2})[月월]?$""")
private val combiningMarksRegex = Regex("""\p{Mn}+""")

private val monthNumberByToken: Map<String, Int> by lazy { buildMonthLookup() }

private fun buildMonthLookup(): Map<String, Int> {
    val map = HashMap<String, Int>(2048)

    fun register(raw: String?, month: Int) {
        if (raw.isNullOrBlank()) return
        val normalized = normalizeMonthToken(raw)
        if (normalized.isNotEmpty()) map.putIfAbsent(normalized, month)
        val ascii = stripAccents(normalized)
        if (ascii.isNotEmpty()) map.putIfAbsent(ascii, month)
    }

    val coreLocales = listOf(
        Locale.ENGLISH,
        Locale.US,
        Locale.UK,
        Locale.CHINESE,
        Locale.SIMPLIFIED_CHINESE,
        Locale.TRADITIONAL_CHINESE,
        Locale.JAPANESE,
        Locale.KOREAN,
        Locale.GERMAN,
        Locale.FRENCH,
        Locale.ITALIAN,
        Locale.forLanguageTag("es"),
        Locale.forLanguageTag("pt"),
        Locale.forLanguageTag("pt-BR"),
        Locale.forLanguageTag("ru"),
        Locale.forLanguageTag("uk"),
        Locale.forLanguageTag("pl"),
        Locale.forLanguageTag("tr"),
        Locale.forLanguageTag("nl"),
        Locale.forLanguageTag("id"),
        Locale.forLanguageTag("vi"),
        Locale.forLanguageTag("ar"),
        Locale.forLanguageTag("th"),
        Locale.forLanguageTag("cs"),
        Locale.forLanguageTag("sv"),
        Locale.forLanguageTag("fi"),
        Locale.getDefault(),
    )

    val styles = arrayOf(
        TextStyle.SHORT,
        TextStyle.SHORT_STANDALONE,
        TextStyle.FULL,
        TextStyle.FULL_STANDALONE,
    )

    fun indexLocale(locale: Locale) {
        val symbols = runCatching { DateFormatSymbols.getInstance(locale) }.getOrNull()
        if (symbols != null) {
            symbols.shortMonths.forEachIndexed { idx, name -> if (idx in 0..11) register(name, idx + 1) }
            symbols.months.forEachIndexed { idx, name -> if (idx in 0..11) register(name, idx + 1) }
        }
        for (month in Month.entries) {
            for (style in styles) {
                register(month.getDisplayName(style, locale), month.value)
            }
        }
    }

    coreLocales.forEach(::indexLocale)
    Locale.getAvailableLocales().forEach(::indexLocale)

    // Explicit multilingual aliases (including CJK numeral months and common abbreviations).
    mapOf(
        "jan" to 1, "january" to 1, "feb" to 2, "february" to 2, "mar" to 3, "march" to 3,
        "apr" to 4, "april" to 4, "may" to 5, "jun" to 6, "june" to 6, "jul" to 7, "july" to 7,
        "aug" to 8, "august" to 8, "sep" to 9, "sept" to 9, "september" to 9,
        "oct" to 10, "october" to 10, "nov" to 11, "november" to 11, "dec" to 12, "december" to 12,
        "mrz" to 3, "maerz" to 3, "mai" to 5, "okt" to 10, "dez" to 12,
        "janv" to 1, "fevr" to 2, "fev" to 2, "avr" to 4, "juin" to 6, "juil" to 7, "aout" to 8,
        "ene" to 1, "abr" to 4, "ago" to 8, "dic" to 12, "out" to 10, "mag" to 5, "giu" to 6, "lug" to 7, "set" to 9, "ott" to 10,
        "янв" to 1, "фев" to 2, "февр" to 2, "мар" to 3, "март" to 3, "апр" to 4, "май" to 5, "мая" to 5,
        "июн" to 6, "июня" to 6, "июл" to 7, "июля" to 7, "авг" to 8, "сен" to 9, "сент" to 9,
        "окт" to 10, "ноя" to 11, "нояб" to 11, "дек" to 12,
        "一月" to 1, "正月" to 1, "二月" to 2, "三月" to 3, "四月" to 4, "五月" to 5, "六月" to 6,
        "七月" to 7, "八月" to 8, "九月" to 9, "十月" to 10, "十一月" to 11, "十二月" to 12, "腊月" to 12,
    ).forEach { (token, month) -> register(token, month) }

    return map
}

private fun normalizeMonthToken(token: String): String =
    token.trim().trimEnd('.', ',').lowercase(Locale.ROOT)

private fun stripAccents(value: String): String =
    combiningMarksRegex.replace(Normalizer.normalize(value, Normalizer.Form.NFD), "")

private fun resolveMonthNumber(token: String): Int? {
    val trimmed = token.trim().trimEnd('.', ',')
    numericMonthTokenRegex.matchEntire(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { month ->
        if (month in 1..12) return month
    }
    val normalized = normalizeMonthToken(trimmed)
    monthNumberByToken[normalized]?.let { return it }
    val ascii = stripAccents(normalized)
    return monthNumberByToken[ascii]
}

private fun buildLocalDateTime(
    year: Int,
    month: Int,
    day: Int,
    hourRaw: Int?,
    minuteRaw: Int?,
    secondRaw: Int?,
    amPm: String?,
): LocalDateTime? {
    if (year !in 1970..2200 || month !in 1..12 || day !in 1..31) return null
    var hour = hourRaw ?: 0
    val minute = minuteRaw ?: 0
    val second = secondRaw ?: 0
    if (!amPm.isNullOrBlank()) {
        val upper = amPm.uppercase(Locale.ROOT)
        if (hour !in 1..12) return null
        hour = when {
            upper == "AM" && hour == 12 -> 0
            upper == "PM" && hour < 12 -> hour + 12
            else -> hour
        }
    }
    if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
    return runCatching { LocalDateTime.of(year, month, day, hour, minute, second) }.getOrNull()
}

/**
 * Parses a replay timestamp string across any OS locale (e.g. `5 Aug 2025 15.38.30`,
 * `15 12月 2026 21.31.55`, `15 déc. 2026 21:31:55`, `2026-12-15 21.31.55`).
 */
fun parseReplayLocalDateTime(rawValue: String): LocalDateTime? {
    val value = rawValue.trim().replace(Regex("\\s+"), " ")
    if (value.isEmpty()) return null

    isoDateTimeRegex.matchEntire(value)?.let { m ->
        return buildLocalDateTime(
            year = m.groupValues[1].toInt(),
            month = m.groupValues[2].toInt(),
            day = m.groupValues[3].toInt(),
            hourRaw = m.groupValues[4].toIntOrNull(),
            minuteRaw = m.groupValues[5].toIntOrNull(),
            secondRaw = m.groupValues[6].toIntOrNull(),
            amPm = m.groupValues[7].ifEmpty { null },
        )
    }

    numericDmyRegex.matchEntire(value)?.let { m ->
        val first = m.groupValues[1].toInt()
        val second = m.groupValues[2].toInt()
        val year = m.groupValues[3].toInt()
        val (day, month) = if (second in 1..12) first to second else second to first
        return buildLocalDateTime(
            year = year,
            month = month,
            day = day,
            hourRaw = m.groupValues[4].toIntOrNull(),
            minuteRaw = m.groupValues[5].toIntOrNull(),
            secondRaw = m.groupValues[6].toIntOrNull(),
            amPm = m.groupValues[7].ifEmpty { null },
        )
    }

    dayMonthYearRegex.matchEntire(value)?.let { m ->
        val month = resolveMonthNumber(m.groupValues[2])
        if (month != null) {
            return buildLocalDateTime(
                year = m.groupValues[3].toInt(),
                month = month,
                day = m.groupValues[1].toInt(),
                hourRaw = m.groupValues[4].toIntOrNull(),
                minuteRaw = m.groupValues[5].toIntOrNull(),
                secondRaw = m.groupValues[6].toIntOrNull(),
                amPm = m.groupValues[7].ifEmpty { null },
            )
        }
    }

    monthDayYearRegex.matchEntire(value)?.let { m ->
        val month = resolveMonthNumber(m.groupValues[1])
        if (month != null) {
            return buildLocalDateTime(
                year = m.groupValues[3].toInt(),
                month = month,
                day = m.groupValues[2].toInt(),
                hourRaw = m.groupValues[4].toIntOrNull(),
                minuteRaw = m.groupValues[5].toIntOrNull(),
                secondRaw = m.groupValues[6].toIntOrNull(),
                amPm = m.groupValues[7].ifEmpty { null },
            )
        }
    }

    yearMonthDayTextRegex.matchEntire(value)?.let { m ->
        val month = resolveMonthNumber(m.groupValues[2])
        if (month != null) {
            return buildLocalDateTime(
                year = m.groupValues[1].toInt(),
                month = month,
                day = m.groupValues[3].toInt(),
                hourRaw = m.groupValues[4].toIntOrNull(),
                minuteRaw = m.groupValues[5].toIntOrNull(),
                secondRaw = m.groupValues[6].toIntOrNull(),
                amPm = m.groupValues[7].ifEmpty { null },
            )
        }
    }

    return null
}

/** Extracts and parses the timestamp from a replay filename, checking parenthesized groups right-to-left. */
fun extractReplayLocalDateTime(name: String): LocalDateTime? {
    val clean = name.removeSuffix(".replay").trim()
    val groups = parenthesizedGroupRegex.findAll(clean).map { it.groupValues[1] }.toList()
    for (index in groups.lastIndex downTo 0) {
        parseReplayLocalDateTime(groups[index])?.let { return it }
    }
    return parseReplayLocalDateTime(clean)
}

fun parseReplayTimestampMillis(name: String, zoneId: ZoneId = ZoneId.systemDefault()): Long? =
    extractReplayLocalDateTime(name)?.atZone(zoneId)?.toInstant()?.toEpochMilli()
