package com.novcloud.echo.domain

import androidx.compose.runtime.Immutable
import com.novcloud.echo.data.ArtRef
import com.novcloud.echo.data.Library
import com.novcloud.echo.data.Names
import com.novcloud.echo.data.mostCommon
import com.novcloud.echo.data.UNKNOWN
import com.novcloud.echo.data.db.PlayEvent
import com.novcloud.echo.data.displayAlbum
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** Calendar periods to date (they accumulate): today, this ISO week (from Monday), this month, this year; and everything. */
enum class StatsRange { Today, Week, Month, Year, All }

/** Where each period starts and the same elapsed point one period back, by the local clock. */
object StatsPeriods {
    fun start(range: StatsRange, today: LocalDate): LocalDate? = when (range) {
        StatsRange.Today -> today
        StatsRange.Week -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        StatsRange.Month -> today.withDayOfMonth(1)
        StatsRange.Year -> today.withDayOfYear(1)
        StatsRange.All -> null
    }

    /** The day after the period ends (its exclusive end), or null for All. */
    fun end(range: StatsRange, today: LocalDate): LocalDate? {
        val start = start(range, today) ?: return null
        return when (range) {
            StatsRange.Today -> start.plusDays(1)
            StatsRange.Week -> start.plusWeeks(1)
            StatsRange.Month -> start.plusMonths(1)
            else -> start.plusYears(1)
        }
    }

    /**
     * The previous period up to the same point: yesterday until this time, last week until this weekday and time,
     * last month until this day of the month (clamped to its length: 31 March compares with up to 28 February) and time, last year likewise.
     */
    fun previous(range: StatsRange, now: ZonedDateTime): Pair<ZonedDateTime, ZonedDateTime>? {
        val start = start(range, now.toLocalDate()) ?: return null
        val zone = now.zone
        return when (range) {
            StatsRange.Today -> start.minusDays(1).atStartOfDay(zone) to now.minusDays(1)
            StatsRange.Week -> start.minusWeeks(1).atStartOfDay(zone) to now.minusWeeks(1)
            StatsRange.Month -> start.minusMonths(1).atStartOfDay(zone) to now.minusMonths(1)
            StatsRange.Year -> start.minusYears(1).atStartOfDay(zone) to now.minusYears(1)
            StatsRange.All -> null
        }
    }
}

@Immutable
data class Ranked(val key: String, val title: String, val subtitle: String, val art: Any?, val ms: Long, val plays: Int)

@Immutable
data class TrendPoint(val date: LocalDate, val ms: Long, val monthly: Boolean = false)

@Immutable
data class Stats(
    val range: StatsRange,
    val date: LocalDate = LocalDate.now(),
    val totalMs: Long = 0,
    val previousMs: Long = 0,
    val plays: Int = 0,
    val songs: Int = 0,
    val artists: Int = 0,
    val activeDays: Int = 0,
    val trend: List<TrendPoint> = emptyList(),
    val hourly: List<Long> = List(24) { 0L },
    val weekday: List<Long> = List(7) { 0L },
    val topSongs: List<Ranked> = emptyList(),
    val topArtists: List<Ranked> = emptyList(),
    val topAlbums: List<Ranked> = emptyList(),
    val topGenres: List<Ranked> = emptyList(),
    val currentStreak: Int = 0,
    val longestStreak: Int = 0,
    val completionRate: Float = 0f,
    /** The poster's strip: the last 28 days for Today and All, the week's 7 days, the month's days, the year's 12 months. */
    val strip: List<Long> = List(28) { 0L },
    /** Days with music in what the strip stands for: the last 28 days for Today, otherwise the range. */
    val stripDays: Int = 0,
    /** The bucket of [trend] (the hour of [hourly] for Today) that holds now; later ones are still to come. */
    val current: Int = 0,
) {
    val empty get() = plays == 0
    /** Whether the previous period up to the same point had music to compare with ([previousMs]). */
    val comparable get() = range != StatsRange.All && previousMs > 0
    val peakHour get() = hourly.indices.maxByOrNull { hourly[it] } ?: 0
    val peakWeekday get() = weekday.indices.maxByOrNull { weekday[it] } ?: 0
}

/** Total orders (ties broken down to the key) so sorts are stable and never see an inconsistent comparator. */
object StatsOrder {
    val byPlays: Comparator<Ranked> = compareByDescending<Ranked> { it.plays }.thenByDescending { it.ms }.thenBy { it.key }
    val byTime: Comparator<Ranked> = compareByDescending<Ranked> { it.ms }.thenByDescending { it.plays }.thenBy { it.key }
}

object StatsEngine {
    /**
     * Each range runs from the local start of its period to [now]: a play counts only the part of it inside the period (a play across the
     * boundary is split there), and its time is spread over the clock hours and days it covers. [Stats.previousMs] is the previous period
     * up to the same point ([StatsPeriods.previous]); All has none.
     */
    fun compute(
        all: List<PlayEvent>, lib: Library, range: StatsRange, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault(),
    ): Stats {
        val zNow = Instant.ofEpochMilli(now).atZone(zone)
        val today = zNow.toLocalDate()
        val from = StatsPeriods.start(range, today)?.atStartOfDay(zone)?.toInstant()?.toEpochMilli() ?: Long.MIN_VALUE
        val until = StatsPeriods.end(range, today)?.atStartOfDay(zone)?.toInstant()?.toEpochMilli() ?: Long.MAX_VALUE
        val hourly = LongArray(24)
        val weekday = LongArray(7)
        val byDay = HashMap<LocalDate, Long>()
        val events = all.mapNotNull { e ->
            val to = minOf(e.startedAt + e.listenedMs.coerceAtLeast(0), until)
            val s = maxOf(e.startedAt, from)
            spread(s, to, zone) { z, ms ->
                hourly[z.hour] += ms
                weekday[z.dayOfWeek.value - 1] += ms
                byDay.merge(z.toLocalDate(), ms, Long::plus)
            }
            when {
                range == StatsRange.All -> e
                s == e.startedAt && to == e.startedAt + e.listenedMs && to > s -> e
                to <= s -> null
                else -> e.copy(startedAt = s, listenedMs = to - s)
            }
        }
        val previousMs = StatsPeriods.previous(range, zNow)?.let { (ps, pe) ->
            val a = ps.toInstant().toEpochMilli()
            val b = pe.toInstant().toEpochMilli()
            all.sumOf { overlap(it.startedAt, it.startedAt + it.listenedMs.coerceAtLeast(0), a, b) }
        } ?: 0L

        val days = all.map { Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate() }.toSortedSet()
        val (current, longest) = streaks(days, today)
        val trend = trend(byDay, range, today, zone, all.minOfOrNull { it.startedAt })

        val songAgg = events.groupBy { it.songId }.map { (id, l) ->
            val e = l.last()
            val s = lib.songById[id]
            Ranked(id.toString(), s?.title ?: Names.clean(e.title), s?.artist ?: Names.clean(e.artist), s?.art ?: ArtRef(e.albumId, -1), l.sumOf { it.listenedMs }, l.size)
        }.sortedWith(StatsOrder.byPlays).take(10)

        val artistMs = HashMap<String, Long>()
        val artistPlays = HashMap<String, Int>()
        val artistSpellings = HashMap<String, MutableList<String>>()
        events.forEach { e ->
            com.novcloud.echo.data.artistsOf(e.artist).filter { it != UNKNOWN }.map { it to Names.key(it) }.distinctBy { it.second }.forEach { (name, key) ->
                if (key.isEmpty()) return@forEach
                artistMs.merge(key, e.listenedMs, Long::plus)
                artistPlays.merge(key, 1, Int::plus)
                artistSpellings.getOrPut(key) { mutableListOf() }.add(name)
            }
        }
        val artistAgg = artistMs.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key }).take(10).map { (key, ms) ->
            val name = lib.artistByKey[key]?.name ?: mostCommon(artistSpellings[key].orEmpty())
            Ranked(name, name, "", name, ms, artistPlays[key] ?: 0)
        }

        val albumAgg = events.groupBy { lib.albumById[it.albumId]?.id ?: it.albumId }.map { (id, l) ->
            val al = lib.albumById[id]
            Ranked(id.toString(), displayAlbum(al?.title ?: Names.clean(l.last().album)), al?.artist ?: Names.clean(l.last().artist), al?.art ?: ArtRef(id, -1), l.sumOf { it.listenedMs }, l.size)
        }.sortedWith(StatsOrder.byTime).take(10)

        val genreAgg = events.groupBy { Names.key(lib.songById[it.songId]?.genre?.ifBlank { null } ?: it.genre) }.filterKeys { it.isNotBlank() }.map { (k, l) ->
            val g = lib.genreByKey[k]?.name ?: Names.clean(l.last().genre)
            Ranked(g, g, "", null, l.sumOf { it.listenedMs }, l.size)
        }.sortedWith(StatsOrder.byTime).take(6)

        val activeDays = byDay.count { it.value > 0 }
        val strip: List<Long>
        val stripDays: Int
        if (range == StatsRange.Today || range == StatsRange.All) {
            val since = today.minusDays(27).atStartOfDay(zone).toInstant().toEpochMilli()
            val recent = HashMap<LocalDate, Long>()
            all.forEach { e ->
                spread(maxOf(e.startedAt, since), e.startedAt + e.listenedMs.coerceAtLeast(0), zone) { z, ms -> recent.merge(z.toLocalDate(), ms, Long::plus) }
            }
            strip = (27 downTo 0).map { recent[today.minusDays(it.toLong())] ?: 0L }
            stripDays = if (range == StatsRange.Today) strip.count { it > 0 } else activeDays
        } else {
            strip = trend.map { it.ms }
            stripDays = activeDays
        }

        return Stats(
            range = range,
            date = today,
            totalMs = events.sumOf { it.listenedMs },
            previousMs = previousMs,
            plays = events.size,
            songs = events.map { it.songId }.distinct().size,
            artists = artistMs.size,
            activeDays = activeDays,
            trend = trend,
            hourly = hourly.toList(),
            weekday = weekday.toList(),
            topSongs = songAgg,
            topArtists = artistAgg,
            topAlbums = albumAgg,
            topGenres = genreAgg,
            currentStreak = current,
            longestStreak = longest,
            completionRate = if (events.isEmpty()) 0f else events.count { it.completed } / events.size.toFloat(),
            strip = strip,
            stripDays = stripDays,
            current = when (range) {
                StatsRange.Today -> zNow.hour
                StatsRange.Week -> today.dayOfWeek.value - 1
                StatsRange.Month -> today.dayOfMonth - 1
                StatsRange.Year -> today.monthValue - 1
                StatsRange.All -> trend.lastIndex.coerceAtLeast(0)
            },
        )
    }

    private fun overlap(from: Long, to: Long, start: Long, end: Long): Long = (minOf(to, end) - maxOf(from, start)).coerceAtLeast(0)

    /** Splits [from, to) at the local clock hours it crosses, so at midnights too (DST days have 23 or 25 hours; each lands on its hour of day). */
    private inline fun spread(from: Long, to: Long, zone: ZoneId, add: (ZonedDateTime, Long) -> Unit) {
        var t = from
        while (t < to) {
            val z = Instant.ofEpochMilli(t).atZone(zone)
            val next = minOf(to, z.truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli())
            add(z, next - t)
            t = next
        }
    }

    /** Today: none (its chart is [Stats.hourly]); Week: Monday to Sunday; Month: each of its days; Year: its 12 months; All: months, the last 24 at most. */
    private fun trend(byDay: Map<LocalDate, Long>, range: StatsRange, today: LocalDate, zone: ZoneId, first: Long?): List<TrendPoint> {
        fun days(from: LocalDate, n: Int) = (0 until n).map { i -> from.plusDays(i.toLong()).let { d -> TrendPoint(d, byDay[d] ?: 0) } }
        fun byMonth(): Map<LocalDate, Long> = HashMap<LocalDate, Long>().also { m -> byDay.forEach { (d, ms) -> m.merge(d.withDayOfMonth(1), ms, Long::plus) } }
        return when (range) {
            StatsRange.Today -> emptyList()
            StatsRange.Week -> days(StatsPeriods.start(range, today)!!, 7)
            StatsRange.Month -> days(today.withDayOfMonth(1), today.lengthOfMonth())
            StatsRange.Year -> {
                val m = byMonth()
                (1..12).map { i -> LocalDate.of(today.year, i, 1).let { d -> TrendPoint(d, m[d] ?: 0, monthly = true) } }
            }
            StatsRange.All -> {
                val m = byMonth()
                val thisMonth = today.withDayOfMonth(1)
                val start = first?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate().withDayOfMonth(1) }?.takeIf { it <= thisMonth }
                    ?: thisMonth.minusMonths(11)
                val months = (ChronoUnit.MONTHS.between(start, thisMonth) + 1).toInt().coerceIn(1, 120)
                val firstMonth = if (months > 24) thisMonth.minusMonths(23) else start
                (0 until months.coerceAtMost(24)).map { i ->
                    val d = firstMonth.plusMonths(i.toLong())
                    TrendPoint(d, m[d] ?: 0, monthly = true)
                }
            }
        }
    }

    private fun streaks(days: Set<LocalDate>, today: LocalDate): Pair<Int, Int> {
        if (days.isEmpty()) return 0 to 0
        var longest = 0
        var run = 0
        var prev: LocalDate? = null
        for (d in days.sorted()) {
            run = if (prev != null && prev.plusDays(1) == d) run + 1 else 1
            longest = maxOf(longest, run)
            prev = d
        }
        var current = 0
        var d = if (today in days) today else today.minusDays(1)
        while (d in days) { current++; d = d.minusDays(1) }
        return current to longest
    }

}
