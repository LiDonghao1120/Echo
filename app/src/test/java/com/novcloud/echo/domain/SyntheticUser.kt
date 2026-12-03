package com.novcloud.echo.domain

import com.novcloud.echo.data.Library
import com.novcloud.echo.data.Names
import com.novcloud.echo.data.Song
import com.novcloud.echo.data.UNKNOWN
import com.novcloud.echo.data.artistsOf
import com.novcloud.echo.data.db.PlayEvent
import com.novcloud.echo.data.db.PlayEvents
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/**
 * A made-up listener over a made-up library (fictional artists only). Four genre clusters of eight artists, two
 * albums of eight songs each (512 songs). The listener has a hidden liking for every song (mostly from its cluster) and plays in
 * sessions the way people do: an album runs on by itself, now and then they pick another song from the same mood;
 * songs they like play through, songs they do not get skipped within seconds.
 */
internal object SyntheticUser {
    val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    val artists = listOf(
        // Dream Pop: loved
        "Ivy Calder", "Nova Lark", "Pale Orchid", "Wren Hollow", "Ash Meridian", "Juniper Vale", "Velvet Moth", "Aria Moss",
        // Post-Rock: liked
        "Harbor Static", "Brightwater", "Zoya Brook", "Otis Fenwick", "Neon Orchard", "Kira Nox", "Rust N' Ribbons", "21 Harbor",
        // Hardstyle: disliked
        "Bass Ignition", "Kraterix", "Volt Rider", "DJ Quillon", "Ravelord Unit", "Pulse Engine", "Ironvolt", "Megavolt Club",
        // Folk: so-so
        "温屿", "林夕照", "沈星河", "晚潮乐队", "周景澜", "陈一舟", "曾小满", "王雾",
    )
    val genres = listOf("Dream Pop", "Post-Rock", "Hardstyle", "Folk")
    private val genreLike = doubleArrayOf(0.92, 0.62, 0.08, 0.38)

    fun song(id: Long, artist: String, album: String, albumId: Long, genre: String, track: Int, year: Int, folder: String, added: Long, durationMs: Long = 200_000) =
        Song(id, "Song $id", artist, album, albumId, "", genre, durationMs, track, 1, year, added, "$folder/$id.mp3", folder, "audio/mpeg", 1)

    fun library(): Library = Library.build(songs())

    fun songs(): List<Song> = buildList {
        artists.forEachIndexed { a, artist ->
            for (b in 0 until 2) for (t in 1..8) {
                val id = (a + 1) * 1000L + b * 100 + t
                val albumId = (a + 1) * 10L + b
                // Local tags are messy: about a third of the files have no genre, some say "Other".
                val h = unit(7, id)
                val genre = if (h < 0.35) "" else if (h < 0.45) "Other" else genres[a / 8]
                add(song(id, artist, "$artist Vol ${b + 1}", albumId, genre, t, 2012 + a + b, "/Music/$artist/Vol ${b + 1}", id))
            }
        }
    }

    fun cluster(s: Song): Int = artists.indexOf(s.artist) / 8

    /** The hidden liking, 0..1: the cluster sets the level, the artist moves it a little, and each song a lot (favourite songs, filler). */
    fun utility(s: Song): Double {
        val a = artists.indexOf(s.artist)
        val base = genreLike[a / 8] + listOf(0.06, 0.03, 0.0, -0.03, -0.06, 0.04, -0.02, 0.0)[a % 8]
        val own = (unit(99, s.id) - 0.5) * 0.8
        return min(1.0, max(0.0, base + own))
    }

    fun at(day: LocalDate, hour: Int, minute: Int = 0): Long = day.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    /**
     * [days] days of listening ending the day before [until] (two sessions a day). Each listen says how it started and
     * ended, as v0.14 writes them; quick skips under 10 s are kept as rows.
     */
    fun history(lib: Library, until: LocalDate, days: Int, seed: Int, sessionsPerDay: Int = 2): List<PlayEvent> {
        val r = Random(seed)
        val byCluster = lib.songs.groupBy { cluster(it) }
        val out = ArrayList<PlayEvent>()
        for (d in days downTo 1) {
            val day = until.minusDays(d.toLong())
            for (sIdx in 0 until sessionsPerDay) {
                var t = at(day, listOf(8, 20, 13)[sIdx % 3], r.nextInt(40))
                val weights = genreLike.map { it.pow(2) + 0.02 }
                var x = r.nextDouble() * weights.sum()
                var g = 0
                while (x > weights[g]) { x -= weights[g]; g++ }
                val pool = byCluster.getValue(g)
                // When they choose a song themselves, they tend to choose one they like.
                val pickWeights = pool.map { utility(it).pow(3) + 0.01 }
                fun choose(): Song {
                    var y = r.nextDouble() * pickWeights.sum()
                    for (k in pool.indices) { y -= pickWeights[k]; if (y <= 0) return pool[k] }
                    return pool.last()
                }
                var cur = choose()
                var origin = PlayEvents.ORIGIN_USER
                repeat(8 + r.nextInt(7)) {
                    val u = utility(cur)
                    val roll = r.nextDouble()
                    val (listened, completed, ending) = when {
                        roll < u -> Triple(cur.durationMs, true, PlayEvents.END_THROUGH)
                        roll < u + (1 - u) * 0.8 -> Triple(3_000L + r.nextLong(20_000), false, PlayEvents.END_SKIPPED)
                        else -> Triple(cur.durationMs / 2, false, PlayEvents.END_SKIPPED)
                    }
                    out += event(cur, t, listened, completed, origin, ending)
                    t += listened + 2_000
                    val album = lib.albumById.getValue(cur.albumId).songs
                    val next = album.getOrNull(album.indexOfFirst { it.id == cur.id } + 1)
                    if (next != null && r.nextDouble() < 0.7) { cur = next; origin = if (completed) PlayEvents.ORIGIN_AUTO else PlayEvents.ORIGIN_USER }
                    else { cur = choose(); origin = PlayEvents.ORIGIN_USER }
                }
            }
        }
        return out
    }

    fun event(s: Song, at: Long, listened: Long, completed: Boolean, origin: Int = 0, ending: Int = 0) = PlayEvent(
        songId = s.id, title = s.title, artist = s.artist, album = s.album, albumId = s.albumId, genre = s.genre,
        startedAt = at, listenedMs = listened, songDurationMs = s.durationMs, completed = completed, songKey = s.key,
        origin = origin, ending = ending,
    )
}

/** The daily mix as v0.13.4 built it (kept here only to measure the new one against). */
internal object LegacyDaily {
    fun daily(lib: Library, events: List<PlayEvent>, now: Long, zone: ZoneId): List<Song> {
        val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val dayStart = today.atStartOfDay(zone).toInstant().toEpochMilli()
        // v0.13 never stored listens under 10 s.
        val past = events.filter { it.startedAt < dayStart && it.listenedMs >= 10_000 }
        val artist = HashMap<String, Double>()
        val genre = HashMap<String, Double>()
        val album = HashMap<Long, Double>()
        val song = HashMap<Long, Double>()
        val lastPlayed = HashMap<Long, Long>()
        for (e in past) {
            val d = 0.5.pow((dayStart - e.startedAt).coerceAtLeast(0) / 86_400_000.0 / 30.0)
            val ratio = if (e.songDurationMs > 0) min(1.0, e.listenedMs.toDouble() / e.songDurationMs) else 0.5
            val w = d * (if (e.completed) 1.0 else 0.4 + 0.6 * ratio)
            artistsOf(e.artist).map { Names.key(it) }.distinct().forEach { if (it != UNKNOWN && it.isNotEmpty()) artist.merge(it, w, Double::plus) }
            val g = lib.songById[e.songId]?.genre ?: e.genre
            if (g.isNotBlank()) genre.merge(Names.key(g), w, Double::plus)
            album.merge(e.albumId, w, Double::plus)
            song.merge(e.songId, w, Double::plus)
            lastPlayed.merge(e.songId, e.startedAt, ::max)
        }
        listOf(artist, genre, song).forEach { m -> val top = m.values.maxOrNull() ?: 1.0; m.replaceAll { _, v -> v / top } }
        album.values.maxOrNull()?.let { top -> album.replaceAll { _, v -> v / top } }
        val seed = today.toEpochDay()
        val scored = lib.songs.map { s ->
            val a = s.artists.maxOf { artist[Names.key(it)] ?: 0.0 }
            val g = genre[Names.key(s.genre)] ?: 0.0
            val al = album[s.albumId] ?: 0.0
            val last = lastPlayed[s.id]
            val recentPenalty = if (last != null && dayStart - last < 36 * 3_600_000L) 0.5 else 0.0
            val overplay = min(0.3, (song[s.id] ?: 0.0) * 0.3)
            val explore = if (last == null) 0.15 else 0.0
            s to (0.4 * a + 0.25 * g + 0.15 * al + explore + unit(seed, s.id) * 0.45 - recentPenalty - overplay)
        }.sortedWith(compareByDescending<Pair<Song, Double>> { it.second }.thenBy { it.first.id }).map { it.first }
        val out = ArrayList<Song>()
        val byArtist = HashMap<String, Int>()
        val byAlbum = HashMap<Long, Int>()
        for (s in scored) {
            if (out.size >= 30) break
            val a = Names.key(s.artists.first())
            if ((byArtist[a] ?: 0) >= 3 || (byAlbum[s.albumId] ?: 0) >= 2) continue
            out += s; byArtist.merge(a, 1, Int::plus); byAlbum.merge(s.albumId, 1, Int::plus)
        }
        return out
    }

    /** v0.13.4's radio for the most-played artist: 12 of its songs shuffled, 13 shuffled songs of artists sharing any genre tag. */
    fun artistRadio(lib: Library, events: List<PlayEvent>, now: Long, zone: ZoneId): List<Song> {
        val seed = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay()
        val aff = HashMap<String, Double>()
        for (e in events.filter { it.listenedMs >= 10_000 }) {
            val d = 0.5.pow((now - e.startedAt).coerceAtLeast(0) / 86_400_000.0 / 30.0)
            val ratio = if (e.songDurationMs > 0) min(1.0, e.listenedMs.toDouble() / e.songDurationMs) else 0.5
            artistsOf(e.artist).map { Names.key(it) }.distinct().forEach { aff.merge(it, d * (if (e.completed) 1.0 else 0.4 + 0.6 * ratio), Double::plus) }
        }
        val top = aff.entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key }).first().key
        val artist = lib.artist(top)!!
        val r = Random(seed * 17)
        val own = artist.songs.shuffled(r).take(12)
        val genres = artist.songs.map { it.genre }.filter { it.isNotBlank() }.toSet()
        val similarArtists = lib.artists.filter { a -> a.name != artist.name && a.songs.any { it.genre in genres } }
            .map { Names.key(it.name) }.sortedWith(compareByDescending<String> { aff[it] ?: 0.0 }.thenBy { it }).take(8).toSet()
        val similar = lib.songs.filter { s -> s.artists.any { Names.key(it) in similarArtists } && s.genre in genres }.shuffled(r)
        val out = ArrayList<Song>()
        val perArtist = HashMap<String, Int>()
        for (s in similar) { if (out.size >= 13) break; if ((perArtist[s.artist] ?: 0) < 2) { out += s; perArtist.merge(s.artist, 1, Int::plus) } }
        return (own + out).distinctBy { it.id }
    }
}
