package com.novcloud.echo.domain

import com.novcloud.echo.data.Library
import com.novcloud.echo.data.Song
import com.novcloud.echo.data.db.PlayEvent
import com.novcloud.echo.ui.stats.StatsTabSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** v0.14.1: the ranges are calendar periods to date (today, this week from Monday, this month, this year) compared with the same point one period back. */
class StatsPeriodsTest {
    private val shanghai = ZoneId.of("Asia/Shanghai")
    private val newYork = ZoneId.of("America/New_York")
    private val min = 60_000L

    private fun song(id: Long, artist: String) = Song(
        id, "Tide $id", artist, "Harbor Lights", 7, "", "Pop", 4 * min, id.toInt(), 1, 2024,
        0, "/music/$id.flac", "/music", "audio/flac", 1000,
    )

    private val lib = Library.build(listOf(song(1, "Ivy Calder"), song(2, "Kira Nox"), song(3, "温屿")))

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0, zone: ZoneId = shanghai) =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    private fun play(songId: Long, start: Long, ms: Long): PlayEvent {
        val s = lib.songById.getValue(songId)
        return PlayEvent(songId = songId, title = s.title, artist = s.artist, album = s.album, albumId = s.albumId, genre = s.genre,
            startedAt = start, listenedMs = ms, songDurationMs = s.durationMs, completed = ms >= s.durationMs)
    }

    private fun stats(range: StatsRange, now: Long, vararg e: PlayEvent, zone: ZoneId = shanghai) = StatsEngine.compute(e.toList(), lib, range, now, zone)

    @Test
    fun theTabsAreTheCalendarPeriodsInOrder() {
        assertEquals(listOf(StatsRange.Today, StatsRange.Week, StatsRange.Month, StatsRange.Year, StatsRange.All), StatsRange.entries)
    }

    @Test
    fun theWeekStartsOnMondayAndSundayIsItsLastDay() {
        val sundayNight = at(2026, 11, 8, 22)
        val events = arrayOf(
            play(1, at(2026, 11, 1, 20), 5 * min), // the Sunday before: last week
            play(2, at(2026, 11, 2, 0, 30), 6 * min), // Monday
            play(3, at(2026, 11, 8, 21), 7 * min), // Sunday
        )
        val w = stats(StatsRange.Week, sundayNight, *events)
        assertEquals(13 * min, w.totalMs)
        assertEquals(2, w.plays)
        assertEquals((2..8).map { LocalDate.of(2026, 11, it) }, w.trend.map { it.date })
        assertEquals(listOf(6 * min, 0, 0, 0, 0, 0, 7 * min), w.trend.map { it.ms })
        assertEquals(6, w.current)
        assertEquals(w.trend.map { it.ms }, w.strip)
        assertEquals(2, w.stripDays)
        assertEquals(5 * min, w.previousMs)

        // One hour into Monday a new week has begun: only Monday so far, the rest still to come.
        val monday = stats(StatsRange.Week, at(2026, 11, 9, 1), *events, play(1, at(2026, 11, 9, 0, 10), 4 * min))
        assertEquals(LocalDate.of(2026, 11, 9), monday.trend.first().date)
        assertEquals(4 * min, monday.totalMs)
        assertEquals(0, monday.current)
        assertEquals(6 * min, monday.previousMs) // last Monday until 01:00
    }

    @Test
    fun aPlayAcrossSundayMidnightIsSplitBetweenTheWeeks() {
        val e = play(2, at(2026, 11, 8, 23, 50), 20 * min)
        val thisWeek = stats(StatsRange.Week, at(2026, 11, 9, 10), e)
        assertEquals(10 * min, thisWeek.totalMs)
        assertEquals(1, thisWeek.plays)
        assertEquals(10 * min, thisWeek.trend[0].ms)
        assertEquals(10 * min, thisWeek.topSongs.single().ms)
        assertEquals(10 * min, thisWeek.hourly[0])
        assertEquals(10 * min, thisWeek.weekday[0])
        assertEquals(0L, thisWeek.weekday[6])
        val lastWeek = stats(StatsRange.Week, at(2026, 11, 8, 23, 59), e.copy(listenedMs = 9 * min))
        assertEquals(9 * min, lastWeek.totalMs)
        assertEquals(9 * min, lastWeek.trend[6].ms)
    }

    @Test
    fun theWeekComparesWithLastWeekUpToTheSameWeekdayAndTime() {
        val wednesdayEvening = at(2026, 11, 11, 20)
        val w = stats(
            StatsRange.Week, wednesdayEvening,
            play(1, at(2026, 11, 3, 9), 10 * min), // last Tuesday
            play(1, at(2026, 11, 4, 19, 50), 30 * min), // last Wednesday, 10 minutes before the point
            play(1, at(2026, 11, 4, 21), 40 * min), // last Wednesday after the point
            play(1, at(2026, 11, 7, 12), 50 * min), // last Saturday
            play(2, at(2026, 11, 10, 8), 3 * min),
        )
        assertEquals(20 * min, w.previousMs)
        assertTrue(w.comparable)
        assertEquals(3 * min, w.totalMs)
    }

    @Test
    fun theMonthComparisonIsClampedToAShorterMonth() {
        val events = arrayOf(
            play(1, at(2027, 2, 28, 9), 5 * min), // before 10:00 on the 28th: counts against 31 March
            play(1, at(2027, 2, 28, 11), 7 * min),
            play(1, at(2027, 3, 1, 9), 2 * min),
        )
        val march31 = stats(StatsRange.Month, at(2027, 3, 31, 10), *events)
        assertEquals(5 * min, march31.previousMs)
        assertEquals(2 * min, march31.totalMs)
        assertEquals(31, march31.trend.size)
        assertEquals(30, march31.current)
        assertEquals(31, march31.strip.size)

        // 28 February compares with January up to the 28th: January's last days are left out.
        val feb28 = stats(
            StatsRange.Month, at(2027, 2, 28, 12),
            play(1, at(2027, 1, 28, 11), 4 * min), play(1, at(2027, 1, 30, 11), 9 * min), play(2, at(2027, 2, 2, 8), min),
        )
        assertEquals(4 * min, feb28.previousMs)
        assertEquals(28, feb28.trend.size)
        assertEquals(27, feb28.current)

        // 31 January compares with all of December up to the 31st at the same time.
        val jan31 = stats(StatsRange.Month, at(2027, 1, 31, 12), play(1, at(2026, 12, 31, 11), 4 * min), play(1, at(2026, 12, 1, 0), 2 * min))
        assertEquals(6 * min, jan31.previousMs)
        assertEquals(29, stats(StatsRange.Month, at(2028, 2, 10, 12)).trend.size) // leap year
    }

    @Test
    fun aPlayAcrossTheMonthBoundaryIsSplit() {
        val e = play(3, at(2026, 10, 31, 23, 55), 10 * min)
        val m = stats(StatsRange.Month, at(2026, 11, 3, 12), e)
        assertEquals(5 * min, m.totalMs)
        assertEquals(30, m.trend.size)
        assertEquals(5 * min, m.trend[0].ms)
        assertEquals(2, m.current)
        assertEquals(1, m.activeDays)
        assertEquals(0L, m.previousMs) // October up to the 3rd at noon; the 31st's last five minutes are long after it
    }

    @Test
    fun theYearRunsFromJanuaryFirstAndSplitsAPlayAcrossNewYear() {
        val e = play(1, at(2026, 12, 31, 23, 50), 20 * min)
        val y = stats(StatsRange.Year, at(2027, 1, 2, 12), e, play(2, at(2026, 1, 1, 10), 3 * min), play(2, at(2026, 1, 2, 13), 3 * min))
        assertEquals(10 * min, y.totalMs)
        assertEquals(12, y.trend.size)
        assertTrue(y.trend.all { it.monthly })
        assertEquals(LocalDate.of(2027, 1, 1), y.trend.first().date)
        assertEquals(10 * min, y.trend[0].ms)
        assertEquals(0, y.current)
        assertEquals(12, y.strip.size)
        assertEquals(1, y.stripDays)
        assertEquals(3 * min, y.previousMs) // 2026 up to 2 January noon: the 13:00 play is after it
        val lastYear = stats(StatsRange.Year, at(2026, 12, 31, 23, 59), e.copy(listenedMs = 9 * min))
        assertEquals(9 * min, lastYear.trend[11].ms)
        assertEquals(11, lastYear.current)
        // 29 February compares with last year up to 28 February.
        val leap = stats(StatsRange.Year, at(2028, 2, 29, 12), play(1, at(2027, 2, 28, 11), 4 * min), play(1, at(2027, 3, 1, 1), 4 * min))
        assertEquals(4 * min, leap.previousMs)
    }

    @Test
    fun comparisonsFollowTheLocalClockAcrossDaylightSaving() {
        // New York springs forward on Sunday 8 March 2026: that day has 23 hours, and "this time yesterday" is still 10:00 on the clock.
        val e = play(1, at(2026, 3, 8, 9, 50, newYork), 20 * min)
        val t = stats(StatsRange.Today, at(2026, 3, 9, 10, zone = newYork), e, zone = newYork)
        assertEquals(10 * min, t.previousMs)
        // ...and on Monday the week has begun, Sunday is last week's.
        val w = stats(StatsRange.Week, at(2026, 3, 9, 10, zone = newYork), e, zone = newYork)
        assertEquals(0L, w.totalMs)
        assertEquals(LocalDate.of(2026, 3, 9), w.trend.first().date)
    }

    @Test
    fun allTimeHasNoComparisonAndKeepsMonthsAndTheLast28Days() {
        val events = arrayOf(play(1, at(2026, 9, 10, 10), 5 * min), play(2, at(2026, 11, 7, 10), 6 * min), play(3, at(2026, 11, 8, 9), 7 * min))
        val a = stats(StatsRange.All, at(2026, 11, 8, 12), *events)
        assertFalse(a.comparable)
        assertEquals(0L, a.previousMs)
        assertEquals(18 * min, a.totalMs)
        assertEquals(listOf(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 10, 1), LocalDate.of(2026, 11, 1)), a.trend.map { it.date })
        assertEquals(listOf(5 * min, 0, 13 * min), a.trend.map { it.ms })
        assertEquals(28, a.strip.size)
        assertEquals(3, a.stripDays)
        assertEquals(2, a.current)
    }

    @Test
    fun theStatsPageOpensOnTodayAndKeepsTheChoiceOnlyAcrossARecreation() {
        assertEquals(StatsRange.Today, StatsTabSelection.open())
        StatsTabSelection.close(StatsRange.Month, changingConfigurations = true)
        assertEquals(StatsRange.Month, StatsTabSelection.open())
        StatsTabSelection.close(StatsRange.Month, changingConfigurations = false)
        assertEquals(StatsRange.Today, StatsTabSelection.open())
        StatsTabSelection.close(StatsRange.Year, changingConfigurations = true)
        assertEquals(StatsRange.Year, StatsTabSelection.open())
        assertEquals(StatsRange.Today, StatsTabSelection.open())
    }
}
