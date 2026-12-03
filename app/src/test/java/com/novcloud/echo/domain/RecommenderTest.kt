package com.novcloud.echo.domain

import com.novcloud.echo.data.Library
import com.novcloud.echo.data.Song
import com.novcloud.echo.data.db.PlayEvent
import com.novcloud.echo.data.db.PlayEvents
import com.novcloud.echo.domain.SyntheticUser.at
import com.novcloud.echo.domain.SyntheticUser.event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.random.Random

/** The v0.14 recommender on a synthetic listener (fictional artists only; see [SyntheticUser]). */
class RecommenderTest {
    private val zone = SyntheticUser.zone
    private val lib = SyntheticUser.library()
    private val day = LocalDate.of(2026, 12, 3)
    private val now = at(day, 19, 30)

    private fun build(events: List<PlayEvent>, now: Long = this.now, favorites: List<Long> = emptyList(), lib: Library = this.lib) =
        Recommender.build(lib, events, now, favorites = favorites, zone = zone)

    private fun model(events: List<PlayEvent>, favorites: List<Long> = emptyList()): Listening =
        Listening(SongIndex.of(lib), events, now, favorites)

    private fun s(id: Long): Song = lib.songById.getValue(id)

    @Test fun skipsLowerASongAndHighSkipSongsLeaveTheDailyMix() {
        val a = s(1001)
        val b = s(1002)
        val base = (1..6).map { event(a, now - it * 86_400_000L, 200_000, true) } + (1..6).map { event(b, now - it * 86_400_000L + 600_000, 200_000, true) }
        val skipsOnB = (1..4).map { event(b, now - it * 43_200_000L - 3_000_000, 4_000, false, ending = PlayEvents.END_SKIPPED) }
        val m0 = model(base)
        val m1 = model(base + skipsOnB)
        val ia = m1.index.indexOf(a.id)
        val ib = m1.index.indexOf(b.id)
        assertEquals(m0.pref(ia), m1.pref(ia), 1e-9)
        assertTrue("skips must lower the song: ${m0.pref(ib)} -> ${m1.pref(ib)}", m1.pref(ib) < m0.pref(ib) - 0.2)
        assertTrue(m1.skipRate(ib) > m1.skipRate(ia))
        // Ten fast skips on a song nobody likes: it is shunned and kept out of every mix.
        val c = s(17_001)
        val shun = (1..10).map { event(c, now - it * 7_200_000L, 5_000, false, ending = PlayEvents.END_SKIPPED) }
        val home = build(SyntheticUser.history(lib, day, 40, seed = 3) + shun)
        assertTrue(model(shun).shunned(m1.index.indexOf(c.id)))
        assertFalse(home.daily!!.songs.any { it.id == c.id })
        assertFalse(home.mixes.any { m -> m.songs.any { it.id == c.id } })
    }

    @Test fun legacyRowsInferSkipsFromTheGapToTheNextListen() {
        val a = s(1001)
        val b = s(1002)
        val skip = event(a, now - 600_000, 12_000, false)
        val next = event(b, now - 600_000 + 14_000, 200_000, true)
        assertTrue(Listening.isSkip(skip, next))
        assertFalse("the last song of an evening is not a skip", Listening.isSkip(skip, null))
        assertFalse("long gap: they stopped, then came back", Listening.isSkip(skip, next.copy(startedAt = now + 3_600_000)))
        assertFalse(Listening.isSkip(event(a, 0, 120_000, false), next))
        assertFalse("stopped while paused", Listening.isSkip(skip.copy(ending = PlayEvents.END_STOPPED), next))
        assertTrue(Listening.isSkip(skip.copy(ending = PlayEvents.END_SKIPPED), null))
    }

    @Test fun likesRiseInScoresAndOpenTheDailyMix() {
        val history = SyntheticUser.history(lib, day, 30, seed = 5)
        val hidden = lib.songs.filter { SyntheticUser.cluster(it) == 1 }.distinctBy { it.artist }.map { it.id }.take(6)
        val without = build(history).daily!!.songs.map { it.id }
        val with = build(history, favorites = hidden).daily!!.songs.map { it.id }
        val before = hidden.count { it in without }
        val after = hidden.count { it in with }
        assertTrue("liked songs should enter the mix: $before -> $after", after >= before + 3)
        val m = model(history, hidden)
        val i = m.index.indexOf(hidden[0])
        assertTrue(m.pref(i) >= model(history).pref(i) + 0.45)
        // Cold start: the likes come first.
        val cold = build(emptyList(), favorites = hidden).daily!!.songs.map { it.id }
        assertTrue(cold.take(10).count { it in hidden } >= 5)
    }

    @Test fun songsPlayedTogetherBecomeNeighbours() {
        // Two songs with nothing in common (artist, album, genre, folder, year) that the user always plays back to back.
        val x = s(1005)
        val y = s(25_007)
        val events = (1..8).flatMap { d ->
            val t = now - d * 86_400_000L
            listOf(event(x, t, 200_000, true), event(y, t + 202_000, 200_000, true, PlayEvents.ORIGIN_USER))
        }
        val index = SongIndex.of(lib)
        assertEquals(0.0, index.contentSim(index.indexOf(x.id), index.indexOf(y.id)), 1e-9)
        val m = model(events)
        val co = CoListening(index, m, now)
        assertEquals(y.id, co.neighbours(index.indexOf(x.id)).first().id)
        assertTrue(co.sim(index.indexOf(x.id), index.indexOf(y.id)) > 0.5)
        // ...and the song radio for x carries y.
        // ...and a mix built around one of them carries the other (song radio, or the artist radio's "heard alongside").
        val home = build(events)
        assertTrue(home.mixes.joinToString { it.id }, home.mixes.any { m -> m.songs.any { it.id == x.id } && m.songs.any { it.id == y.id } })
        // A skip between them is no association.
        val skipped = (1..8).flatMap { d ->
            val t = now - d * 86_400_000L
            listOf(event(x, t, 200_000, true), event(y, t + 202_000, 4_000, false, ending = PlayEvents.END_SKIPPED))
        }
        assertEquals(0.0, CoListening(index, model(skipped), now).sim(index.indexOf(x.id), index.indexOf(y.id)), 1e-9)
    }

    /**
     * Offline evaluation: history up to a day, then the same listener's next 7 days. A daily-mix song is a hit when
     * the listener plays it through in that week. New algorithm vs. the v0.13.4 daily mix vs. 30 random songs.
     */
    @Test fun dailyMixReflectsTasteFarAboveChance() {
        val res = Evaluation.run(lib, days = 8)
        println("EchoRec eval: " + res)
        assertTrue("new $res", res.newHit > res.randomHit * 2.2)
        assertTrue("new vs old $res", res.newHit > res.oldHit + 0.07)
        assertTrue("utility $res", res.newUtility > res.oldUtility + 0.08 && res.newUtility > res.randomUtility + 0.3)
        assertTrue("disliked cluster $res", res.newDisliked < 0.05)
        assertTrue("artist radio $res", res.newRadioUtility > res.oldRadioUtility + 0.05 && res.newRadioHit > res.oldRadioHit)
    }

    @Test fun dailyMixRespectsCapsAndIsDeterministic() {
        val history = SyntheticUser.history(lib, day, 45, seed = 11)
        val a = build(history)
        val daily = a.daily!!.songs
        assertEquals(Recommender.DAILY_SIZE, daily.size)
        assertEquals(daily.size, daily.map { it.id }.toSet().size)
        assertTrue("artist cap", daily.groupBy { it.artist }.values.all { it.size <= 3 })
        assertTrue("album cap", daily.groupBy { it.albumId }.values.all { it.size <= 2 })
        // Same day, same input (in any order, library in any order) = the same home page.
        val b = Recommender.build(Library.build(lib.songs.reversed()), history.shuffled(Random(4)), now + 3_600_000, zone = zone)
        assertEquals(daily.map { it.id }, b.daily!!.songs.map { it.id })
        // Today's listening does not move today's mix.
        val c = build(history + event(s(1003), now - 60_000, 200_000, true), now + 7_200_000)
        assertEquals(daily.map { it.id }, c.daily!!.songs.map { it.id })
        // The next day it changes, but keeps the taste.
        val next = build(history, now + 86_400_000)
        val overlap = next.daily!!.songs.count { s -> daily.any { it.id == s.id } }
        assertTrue("overlap $overlap", overlap in 5..26)
        val util = next.daily!!.songs.map { SyntheticUser.utility(it) }.average()
        assertTrue("next day utility $util", util > 0.6)
    }

    @Test fun madeForYouMixesExplainThemselvesAndDoNotRepeat() {
        val history = SyntheticUser.history(lib, day, 60, seed = 21)
        val liked = lib.songs.filter { it.artist == "Ivy Calder" }.map { it.id }.take(8)
        val home = build(history, favorites = liked)
        val mixes = home.mixes
        assertTrue(mixes.size in 5..8)
        assertEquals(mixes.size, mixes.map { it.id }.toSet().size)
        assertTrue(mixes.all { it.reason != null && it.songs.size >= 5 })
        assertTrue(mixes.any { it.kind == MixKind.Favorites })
        assertTrue(mixes.any { it.kind == MixKind.Artist && it.reason!!.kind == ReasonKind.ArtistPlays })
        val sets = mixes.map { m -> m.songs.map { it.id }.toSet() }
        for (i in sets.indices) for (j in i + 1 until sets.size) {
            val inter = sets[i].count { it in sets[j] }
            assertTrue("${mixes[i].id} ~ ${mixes[j].id}", inter * 2 <= minOf(sets[i].size, sets[j].size))
        }
        // The artist radio for the top artist starts with that artist's own best songs, not a shuffle.
        val radio = mixes.first { it.kind == MixKind.Artist }
        val own = radio.songs.filter { it.artist == radio.title }
        assertTrue(own.size >= 5)
        assertTrue(radio.songs.none { SyntheticUser.cluster(it) == 2 })
        // No genre mix for a tag that says nothing.
        assertTrue(mixes.none { it.kind == MixKind.Genre && it.title.equals("Other", true) })
        // The new-songs mix: never played, and ranked by taste.
        mixes.firstOrNull { it.kind == MixKind.Fresh }?.let { f ->
            val heard = history.map { it.songId }.toSet()
            assertTrue(f.songs.none { it.id in heard })
        }
        assertTrue(home.diag.startsWith("songs=512"))
    }

    @Test fun meaninglessGenresGetNoMix() {
        val songs = SyntheticUser.songs().mapIndexed { i, s -> if (i % 2 == 0) s.copy(genre = "Other") else s.copy(genre = "") }
        val l = Library.build(songs)
        val home = Recommender.build(l, emptyList(), now, zone = zone)
        assertTrue(home.mixes.none { it.kind == MixKind.Genre })
        assertFalse(SongIndex.meaningfulGenre("other", 300, 512))
        assertFalse(SongIndex.meaningfulGenre("其他", 300, 512))
        assertFalse(SongIndex.meaningfulGenre("pop", 400, 512))
        assertTrue(SongIndex.meaningfulGenre("dream pop", 128, 512))
    }

    @Test fun coldStartIsOrderedAndDeterministic() {
        val a = build(emptyList())
        val b = build(emptyList())
        assertEquals(a.daily!!.songs.map { it.id }, b.daily!!.songs.map { it.id })
        assertEquals(Recommender.DAILY_SIZE, a.daily!!.songs.size)
        assertTrue(a.mixes.isNotEmpty())
        val fresh = a.mixes.first { it.kind == MixKind.Fresh }
        assertEquals(ReasonKind.FreshNewest, fresh.reason!!.kind)
        // Newest first among never-played songs (ids grow with the time they were added).
        assertEquals(lib.songs.maxOf { it.dateAdded }, fresh.songs.maxOf { it.dateAdded })
        assertTrue(a.mixes.filter { it.kind == MixKind.Artist }.all { it.reason!!.kind == ReasonKind.ArtistLibrary })
        val other = build(emptyList(), now + 86_400_000)
        assertNotEquals(a.daily!!.songs.map { it.id }, other.daily!!.songs.map { it.id })
    }

    @Test fun pinnedDailyStaysForTheDay() {
        val history = SyntheticUser.history(lib, day, 20, seed = 8)
        val first = build(history).daily!!.songs.map { it.id }
        val later = Recommender.build(lib, history + SyntheticUser.history(lib, day.plusDays(1), 1, seed = 9), now + 3_600_000, pinned = first, zone = zone)
        assertEquals(first, later.daily!!.songs.map { it.id })
    }

    /** 10,000 songs and 50,000 listens: the home page must stay well inside a background recompute. */
    @Test fun largeLibraryIsFast() {
        val songs = (0 until 10_000).map { i ->
            val a = i / 50
            SyntheticUser.song(100_000L + i, "Artist ${a % 200}", "Album ${i / 10}", 5_000L + i / 10, listOf("Dream Pop", "Post-Rock", "Folk", "Jazz", "")[a % 5],
                i % 10 + 1, 1990 + a % 30, "/Music/A${a % 200}/B${i / 10}", i.toLong())
        }
        val big = Library.build(songs)
        val r = Random(1)
        var t = now - 365L * 86_400_000
        val events = ArrayList<PlayEvent>(50_000)
        var cur = r.nextInt(songs.size)
        while (events.size < 50_000) {
            val s = songs[cur]
            val skip = r.nextDouble() < 0.2
            val listened = if (skip) 5_000L else 200_000L
            events += event(s, t, listened, !skip, ending = if (skip) PlayEvents.END_SKIPPED else PlayEvents.END_THROUGH)
            t += listened + if (r.nextDouble() < 0.08) 3 * 3_600_000L else 2_000L
            cur = if (r.nextDouble() < 0.6) (cur + 1) % songs.size else (r.nextInt(400) * 25) % songs.size
        }
        Recommender.build(big, events, now, favorites = songs.take(200).map { it.id }, zone = zone)
        val start = System.nanoTime()
        val home = Recommender.build(big, events, now, favorites = songs.take(200).map { it.id }, zone = zone)
        val ms = (System.nanoTime() - start) / 1_000_000
        println("EchoRec perf: 10k songs / 50k events: ${ms}ms; ${home.diag}")
        assertEquals(Recommender.DAILY_SIZE, home.daily!!.songs.size)
        assertTrue("took ${ms}ms", ms < 6_000)
    }
}

/** Hit rate of each daily mix on the listener's next week, averaged over several days and listeners. */
internal object Evaluation {
    data class Result(
        val newHit: Double, val oldHit: Double, val randomHit: Double,
        val newUtility: Double, val oldUtility: Double, val randomUtility: Double, val newDisliked: Double, val oldDisliked: Double,
        val oracleHit: Double, val newRadioHit: Double, val oldRadioHit: Double, val newRadioUtility: Double, val oldRadioUtility: Double,
    ) {
        override fun toString() = ("daily hit@30 new %.3f old %.3f random %.3f (oracle %.3f) | mean liking new %.3f old %.3f random %.3f | " +
            "disliked share new %.3f old %.3f | top-artist radio hit new %.3f old %.3f, liking new %.3f old %.3f").format(
            newHit, oldHit, randomHit, oracleHit, newUtility, oldUtility, randomUtility, newDisliked, oldDisliked,
            newRadioHit, oldRadioHit, newRadioUtility, oldRadioUtility,
        )
    }

    fun run(lib: Library, days: Int): Result {
        val zone = SyntheticUser.zone
        var orh = 0.0
        var nrh = 0.0; var orah = 0.0; var nru = 0.0; var oru = 0.0
        var nh = 0.0; var oh = 0.0; var rh = 0.0; var nu = 0.0; var ou = 0.0; var ru = 0.0; var nd = 0.0; var od = 0.0
        var count = 0
        for (k in 0 until days) {
            val day = LocalDate.of(2026, 11, 1).plusDays(k * 3L)
            val now = SyntheticUser.at(day, 7, 0)
            val history = SyntheticUser.history(lib, day, 45, seed = 100 + k)
            val future = SyntheticUser.history(lib, day.plusDays(8), 7, seed = 500 + k).filter { it.completed }.map { it.songId }.toSet()
            val fresh = Recommender.build(lib, history, now, zone = zone).daily!!.songs
            val old = LegacyDaily.daily(lib, history, now, zone)
            val rnd = lib.songs.shuffled(Random(k)).take(30)
            fun hit(l: List<Song>) = l.count { it.id in future } / l.size.toDouble()
            fun util(l: List<Song>) = l.map { SyntheticUser.utility(it) }.average()
            fun disliked(l: List<Song>) = l.count { SyntheticUser.cluster(it) == 2 } / l.size.toDouble()
            // Knows the hidden liking: the 30 best songs not heard in the last two days, under the same caps.
            val recent = history.filter { it.startedAt > now - 2 * 86_400_000L }.map { it.songId }.toSet()
            val oracle = ArrayList<Song>()
            for (s in lib.songs.filter { it.id !in recent }.sortedWith(compareByDescending<Song> { SyntheticUser.utility(it) }.thenBy { it.id })) {
                if (oracle.size == 30) break
                if (oracle.count { it.artist == s.artist } < 3 && oracle.count { it.albumId == s.albumId } < 2) oracle += s
            }
            orh += hit(oracle)
            val radio = Recommender.build(lib, history, now, zone = zone).mixes.first { it.kind == MixKind.Artist }.songs
            val oldRadio = LegacyDaily.artistRadio(lib, history, now, zone)
            nrh += hit(radio); orah += hit(oldRadio); nru += util(radio); oru += util(oldRadio)
            nh += hit(fresh); oh += hit(old); rh += hit(rnd)
            nu += util(fresh); ou += util(old); ru += util(rnd)
            nd += disliked(fresh); od += disliked(old)
            count++
        }
        return Result(nh / count, oh / count, rh / count, nu / count, ou / count, ru / count, nd / count, od / count, orh / count,
            nrh / count, orah / count, nru / count, oru / count)
    }
}
