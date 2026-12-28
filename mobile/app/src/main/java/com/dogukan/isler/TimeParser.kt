package com.dogukan.isler

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.MonthDay
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** Finds a Turkish time expression in free text: "15 dk cansunun yanına git", "merve hanımı ara öğlen", "yarın 9'da". */
object TimeParser {
    data class Result(val at: LocalDateTime?, val title: String)

    val NOON: LocalTime = LocalTime.of(12, 30)
    val MORNING: LocalTime = LocalTime.of(9, 0)
    val EVENING: LocalTime = LocalTime.of(18, 0)

    private val turkish = Locale.forLanguageTag("tr")
    private val numbers = mapOf(
        "bir" to 1, "iki" to 2, "uc" to 3, "dort" to 4, "bes" to 5, "alti" to 6, "yedi" to 7, "sekiz" to 8, "dokuz" to 9,
        "on" to 10, "on bir" to 11, "on iki" to 12, "on bes" to 15, "yirmi" to 20, "yirmi bes" to 25, "otuz" to 30,
        "kirk" to 40, "kirk bes" to 45, "elli" to 50,
    )
    private val weekdays = mapOf(
        "pazartesi" to DayOfWeek.MONDAY, "sali" to DayOfWeek.TUESDAY, "carsamba" to DayOfWeek.WEDNESDAY,
        "persembe" to DayOfWeek.THURSDAY, "cumartesi" to DayOfWeek.SATURDAY, "cuma" to DayOfWeek.FRIDAY, "pazar" to DayOfWeek.SUNDAY,
    )

    private val months = listOf("ocak", "subat", "mart", "nisan", "mayis", "haziran", "temmuz", "agustos", "eylul", "ekim", "kasim", "aralik")

    private const val START = "(?<![a-z0-9])(?<!\\d[.,:])"
    private const val END = "(?![a-z0-9])(?:\\s+(?:falan|filan|gibi)(?![a-z0-9]))?"
    private const val AFTER = "(?:'?(?:ya|ye|a|e))?(?:\\s+(?:sonraya|sonra|icinde|icerisinde))?(?!\\s+once)"
    private const val AT = "(?:'?(?:de|da|te|ta|ye|ya|e|a))?"
    private val words = numbers.keys.sortedByDescending { it.length }.joinToString("|")
    private val count = "(\\d{1,3}(?:[.,]\\d)?|yarim|$words)(\\s+bucuk)?"

    private val hours = Regex("$START$count\\s*(?:saat|sa)(?:\\s+(\\d{1,2})\\s*(?:dk|dakika|dakka))?$AFTER$END")
    private val minutes = Regex("$START$count\\s*(?:dk|dakika|dakka)$AFTER$END")
    private val days = Regex("$START$count\\s*(gun|hafta)\\s+(?:sonraya|sonra|icinde)$END")
    private val calendar = Regex("$START(\\d{1,2})\\s+(${months.joinToString("|")})(?:'?(?:da|de|ta|te|a|e|ya|ye))?$END")
    private val day = Regex("$START(?:(bugun)|(yarin)a?|(obur\\s+gun)e?|(haftaya\\s+)?(${weekdays.keys.joinToString("|")})(?:\\s+gunu|'?(?:ya|ye|a|e))?|(haftaya))$END")
    private val part = Regex("$START(ogleden\\s+sonra|oglen|ogleyin|oglene|ogle|sabahleyin|sabaha|sabah|aksam\\s*ustu|aksama|aksam|gece)" +
        "(?:\\s+(?:saat\\s+)?(\\d{1,2})(?:[:.](\\d{2})|(\\s+bucuk))?$AT(?!\\s*(?:dk|dakika|saat|gun|[.,:]?\\d)))?$END")
    private val clock = Regex("$START(?:saat\\s+)?(\\d{1,2})[:.](\\d{2})$AT(?![.:]?\\d)(?!\\s*(?:tl|lira|gb|tb|mb|kg|cm|mm|euro|dolar|usd)(?![a-z]))$END")
    private val hour = Regex("$START(?:saat\\s+(\\d{1,2}|$words)(\\s+bucuk)?$AT|(\\d{1,2})'?(?:de|da|te|ta)|(\\d{1,2}|$words)\\s+bucuk(?:ta|a))$END")

    fun parse(text: String, now: LocalDateTime): Result {
        val folded = fold(text)

        minutesFromNow(folded)?.let { (total, range) -> return Result(now.plusMinutes(total), strip(text, listOf(range))) }

        val used = mutableListOf<IntRange>()
        val countMatch = days.find(folded)
        val calendarMatch = calendar.find(folded)
        val fixedDate = when {
            countMatch != null -> now.toLocalDate().plusDays((amount(countMatch) * if (countMatch.groupValues[3] == "gun") 1 else 7).toLong())
            calendarMatch != null -> calendarDate(calendarMatch, now.toLocalDate()) ?: return Result(null, text.trim())
            else -> null
        }
        (countMatch ?: calendarMatch)?.let { used += it.range }
        val dayMatch = if (fixedDate == null) day.find(folded) else null
        val partMatch = part.find(folded)
        var time: LocalTime? = null
        var ambiguous = false // "9'da" may mean 09:00 or 21:00

        fun take(h: Int, m: Int, exact: Boolean, range: IntRange) {
            if (time != null || h > 23 || m > 59) return
            val named = partMatch?.groupValues?.get(1)
            val resolved = when {
                exact || h > 12 -> h
                named == null -> if (h in 1..6) h + 12 else h.also { ambiguous = it in 7..11 }
                named.startsWith("sabah") -> h
                named == "gece" -> if (h == 12) 0 else if (h >= 7) h + 12 else h
                h < 12 && (h <= 6 || !named.startsWith("ogle")) -> h + 12
                else -> h
            }
            time = LocalTime.of(resolved, m)
            used += range
        }

        partMatch?.let { m ->
            m.groupValues[2].toIntOrNull()?.let { h ->
                take(h, m.groupValues[3].toIntOrNull() ?: if (m.groupValues[4].isNotEmpty()) 30 else 0, exact = false, m.range)
            }
        }
        clock.find(folded)?.let { m ->
            val h = m.groupValues[1]
            take(h.toInt(), m.groupValues[2].toInt(), exact = h.startsWith("0"), m.range)
        }
        hour.find(folded)?.let { m ->
            val g = m.groupValues
            val token = g[1].ifEmpty { g[3].ifEmpty { g[4] } }
            val half = g[2].isNotEmpty() || g[4].isNotEmpty()
            take(token.toIntOrNull() ?: numbers.getValue(token), if (half) 30 else 0, exact = false, m.range)
        }
        partMatch?.let { m ->
            used += m.range
            if (time == null) time = when {
                m.groupValues[1].startsWith("ogleden") -> LocalTime.of(14, 0)
                m.groupValues[1].startsWith("ogle") -> NOON
                m.groupValues[1].startsWith("sabah") -> MORNING
                m.groupValues[1].endsWith("ustu") -> LocalTime.of(17, 0)
                m.groupValues[1] == "gece" -> LocalTime.of(22, 0)
                else -> EVENING
            }
        }

        if (fixedDate != null) {
            // "2 gün sonra" without a time means the same time of day.
            val at = time?.let(fixedDate::atTime) ?: if (countMatch != null) now.toLocalTime().let(fixedDate::atTime) else fixedDate.atTime(MORNING)
            return if (at.isAfter(now)) Result(at, strip(text, used)) else Result(null, text.trim())
        }

        val isToday = dayMatch != null && dayMatch.groupValues[1].isNotEmpty()
        if (time == null && (dayMatch == null || isToday)) return Result(null, text.trim())
        dayMatch?.let { used += it.range }

        val at = resolve(dayMatch, isToday, time ?: MORNING, ambiguous, now)
        return if (at.isAfter(now)) Result(at, strip(text, used)) else Result(null, text.trim())
    }

    private fun resolve(match: MatchResult?, isToday: Boolean, time: LocalTime, ambiguous: Boolean, now: LocalDateTime): LocalDateTime {
        val today = now.toLocalDate()
        val evening = if (ambiguous) today.atTime(time.plusHours(12)) else null
        if (match == null || isToday) {
            val at = today.atTime(time)
            return when {
                at.isAfter(now) -> at
                evening != null && evening.isAfter(now) -> evening
                isToday -> at
                else -> at.plusDays(1)
            }
        }
        val g = match.groupValues
        val date: LocalDate = when {
            g[2].isNotEmpty() -> today.plusDays(1)
            g[3].isNotEmpty() -> today.plusDays(2)
            g[6].isNotEmpty() -> today.plusWeeks(1)
            g[4].isNotEmpty() -> today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)).with(TemporalAdjusters.nextOrSame(weekdays.getValue(g[5])))
            else -> today.with(TemporalAdjusters.nextOrSame(weekdays.getValue(g[5]))).let {
                if (it.atTime(time).isAfter(now)) it else it.plusWeeks(1)
            }
        }
        return date.atTime(time)
    }

    /** This year's date, or next year's if it has passed. Null for a day that does not exist. */
    private fun calendarDate(match: MatchResult, today: LocalDate): LocalDate? = runCatching {
        val date = MonthDay.of(months.indexOf(match.groupValues[2]) + 1, match.groupValues[1].toInt())
        date.atYear(if (date.atYear(today.year).isBefore(today)) today.year + 1 else today.year)
    }.getOrNull()

    private fun minutesFromNow(folded: String): Pair<Long, IntRange>? {
        val h = hours.find(folded)
        val m = minutes.find(folded)
        val total = when {
            h != null -> amount(h) * 60 + (h.groupValues[3].toIntOrNull() ?: 0)
            m != null -> amount(m)
            else -> return null
        }
        return total.toLong().takeIf { it > 0 }?.let { it to (h ?: m)!!.range }
    }

    private fun amount(match: MatchResult): Double {
        val token = match.groupValues[1]
        val base = if (token == "yarim") 0.5 else numbers[token]?.toDouble() ?: token.replace(',', '.').toDouble()
        return base + if (match.groupValues[2].isNotEmpty()) 0.5 else 0.0
    }

    private fun strip(text: String, ranges: List<IntRange>): String {
        val kept = text.filterIndexed { i, _ -> ranges.none { i in it } }
            .replace(Regex("\\s+"), " ").trim { it.isWhitespace() || it in ",.-;:" }
        return kept.ifEmpty { text.trim() }.replaceFirstChar { it.titlecase(turkish) }
    }

    /** Lower-cases and removes Turkish accents one char at a time, so match positions stay valid in the original text. */
    fun fold(text: String) = buildString(text.length) {
        for (c in text) append(
            when (c) {
                'I', 'İ', 'ı', 'î' -> 'i'
                'ş', 'Ş' -> 's'
                'ç', 'Ç' -> 'c'
                'ğ', 'Ğ' -> 'g'
                'ö', 'Ö' -> 'o'
                'ü', 'Ü', 'û' -> 'u'
                'â' -> 'a'
                '’', '‘', '`', '´' -> '\''
                else -> c.lowercaseChar()
            }
        )
    }
}
