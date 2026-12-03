package com.novcloud.echo.domain

import androidx.compose.runtime.Immutable
import com.novcloud.echo.data.Album
import com.novcloud.echo.data.Artist
import com.novcloud.echo.data.Library
import com.novcloud.echo.data.Song
import com.novcloud.echo.data.UNKNOWN
import com.novcloud.echo.data.db.PlayEvent
import com.novcloud.echo.data.db.PlayEvents
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh

enum class MixKind { Daily, Genre, Artist, Rediscover, Fresh, Moment, Favorites, Song }

/** Why a mix is on the home page, shown on its card. [names] are display names (artist, genre, song title). */
enum class ReasonKind { ArtistPlays, ArtistLibrary, SongRadio, Liked, LikedPlus, Rediscover, Moment, FreshTaste, FreshNewest, GenrePlays, GenreLibrary }

@Immutable
data class MixReason(val kind: ReasonKind, val names: List<String> = emptyList(), val count: Int = 0)

@Immutable
data class Mix(
    val id: String,
    val title: String,
    val kind: MixKind,
    val songs: List<Song>,
    val slot: Int = 0,
    val reason: MixReason? = null,
)

@Immutable
data class HomeData(
    val day: LocalDate = LocalDate.now(),
    val daily: Mix? = null,
    val mixes: List<Mix> = emptyList(),
    val recent: List<Song> = emptyList(),
    val mostPlayed: List<Pair<Song, Int>> = emptyList(),
    val recentlyAdded: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val hasHistory: Boolean = false,
    val playCounts: Map<Long, Int> = emptyMap(),
    val ready: Boolean = false,
    /** One short line for the diagnostic log (EchoRec): signal counts, the daily mix's make-up, each mix and its seed. */
    val diag: String = "",
) {
    fun mix(id: String): Mix? = if (daily?.id == id) daily else mixes.firstOrNull { it.id == id }
}

/**
 * The home page's recommendations. Daily Mix: songs the user loves but has not heard for two days, songs like what
 * they played this week, old favourites gone quiet and a few unheard songs close to their taste, picked with MMR under
 * artist/album caps and ordered so neighbours sit together; a day-keyed value only rotates among the strongest
 * candidates. Made for You: mixes that each carry the reason they exist. See Taste.kt for the model.
 */
object Recommender {
    const val DAILY_SIZE = 30
    internal const val MIX_SIZE = 25
    internal const val MAX_MIXES = 8

    /** [pinned] is today's daily mix as first shown; it is kept while most of its songs are still in the library. */
    fun build(
        lib: Library,
        events: List<PlayEvent>,
        now: Long = System.currentTimeMillis(),
        pinned: List<Long>? = null,
        favorites: List<Long> = emptyList(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): HomeData {
        val t0 = System.nanoTime()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        if (lib.songs.isEmpty()) return HomeData(day = today, ready = lib.loaded)
        val dayStart = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val index = SongIndex.of(lib)
        val live = Listening(index, events, now, favorites)
        val liveSim = Similarity(index, CoListening(index, live, now))
        val daySalt = today.toEpochDay()

        val kept = pinned?.mapNotNull { lib.songById[it] }?.takeIf { it.size * 2 > pinned.size }
        val dailyNote: String
        val dailySongs = if (kept != null) {
            dailyNote = "pinned ${kept.size}"
            kept
        } else {
            // Only history from before today, so the mix does not move with today's listening.
            val past = Listening(index, events, dayStart - 1, favorites)
            val pastSim = Similarity(index, CoListening(index, past, dayStart - 1))
            val (ids, note) = DailyMix(index, past, pastSim, daySalt).build()
            dailyNote = note
            ids.map { index.songs[it] }
        }
        val daily = Mix("daily", "", MixKind.Daily, dailySongs)

        val mixes = Mixes(index, live, liveSim, now, zone, daySalt, favorites).build()

        val recentIds = LinkedHashSet<Long>()
        for (k in live.timeline.indices.reversed()) {
            val e = live.timeline[k]
            if (live.skipped[k] || e.listenedMs < PlayEvents.MIN_LISTEN_MS || live.timelineIdx[k] < 0) continue
            recentIds += e.songId
            if (recentIds.size >= 20) break
        }
        val recent = recentIds.mapNotNull { lib.songById[it] }
        val counted = (0 until index.n).filter { live.plays[it] > 0 }
        val most = counted.map { Scored(it, index.ids[it], live.plays[it].toDouble()) }.sortedWith(byScore).take(10)
            .map { index.songs[it.i] to live.plays[it.i] }
        val playCounts = counted.associate { index.ids[it] to live.plays[it] }
        val added = lib.albums.sortedByDescending { it.dateAdded }.take(12)
        val artistOrder = live.artistAff.entries.filter { it.value > 0 }
            .sortedWith { a, b -> val c = b.value.compareTo(a.value); if (c != 0) c else a.key.compareTo(b.key) }.map { it.key }
            .ifEmpty { index.byArtist.entries.sortedWith { a, b -> val c = b.value.size.compareTo(a.value.size); if (c != 0) c else a.key.compareTo(b.key) }.map { it.key } }
        val artists = artistOrder.mapNotNull { lib.artist(index.artistName[it] ?: it) }.filter { it.name != UNKNOWN }.distinctBy { it.name }.take(12)

        val ms = (System.nanoTime() - t0) / 1_000_000
        val diag = "songs=${index.n} events=${events.size} listens=${live.listens} skips=${live.skipCount} picked=${live.userPicked} " +
            "likes=${live.favCount} pairs=${liveSim.co.pairs} nbrs=${liveSim.co.songsWithNeighbours} | daily $dailyNote | " +
            "mixes ${mixes.joinToString(" ") { describe(it) }} | ${ms}ms"
        return HomeData(today, daily, mixes, recent, most, added, artists, events.isNotEmpty(), playCounts, ready = true, diag = diag)
    }

    private fun describe(m: Mix): String {
        val seed = m.reason?.names?.joinToString("+") { it.take(16) }.orEmpty()
        return m.kind.name.lowercase() + (if (seed.isNotEmpty()) "($seed)" else "") + "×" + m.songs.size
    }

    /** Daily-mix bucket targets out of [DAILY_SIZE]: loved, like this week, old favourites, unheard. */
    internal val QUOTAS = intArrayOf(12, 10, 4, 4)
}

/** Builds the 30-song Daily Mix from history before today. */
internal class DailyMix(
    private val index: SongIndex,
    private val m: Listening,
    private val sim: Similarity,
    private val daySalt: Long,
) {
    private val n = index.n
    /** Which bucket each picked song came from (0 loved, 1 like recent, 2 rediscover, 3 unheard; absent = the rest). */
    val bucketOf = HashMap<Long, Int>()

    fun build(): Pair<List<Int>, String> {
        val recentSim = recentNeighbours()
        val favNear = likedNeighbours(index, m, sim)
        val cold = !m.hasHistory
        val ok = BooleanArray(n) { !m.shunned(it) && m.daysSincePlayed(it) >= 2.0 }
        val skipPenalty = DoubleArray(n) { 0.6 * max(0.0, m.skipRate(it) - 0.15) }

        val heavy = ArrayList<Scored>()
        val similar = ArrayList<Scored>()
        val rediscover = ArrayList<Scored>()
        val discover = ArrayList<Scored>()
        val general = ArrayList<Scored>()
        for (i in 0 until n) {
            if (!ok[i]) continue
            val id = index.ids[i]
            val pref = m.pref(i)
            val fit = m.fit(i)
            val rs = max(recentSim[i], if (cold) favNear[i] else 0.0)
            val opener = if (index.songs[i].track == 1) 1.0 else 0.0
            if (pref > 0.3) heavy += Scored(i, id, pref + 0.15 * fit - skipPenalty[i])
            // Heard songs are judged by how they went (a skipped neighbour sinks), unheard ones by how they fit.
            if (rs > 0.05) similar += Scored(i, id, rs * (0.5 + 0.5 * (if (m.heard[i] || m.fav[i]) pref else max(0.0, fit)).coerceIn(-1.0, 1.0)) - skipPenalty[i])
            val life = m.lifetime(i)
            val days = m.daysSincePlayed(i)
            if (life >= 0.45 && days >= 30 && (m.plays[i] >= 2 || m.fav[i]) && m.skipRate(i) <= 0.35) rediscover += Scored(i, id, life * min(1.0, 0.5 + days / 120.0))
            if (!m.heard[i] && !m.fav[i]) {
                val s = 0.6 * max(0.0, fit) + 0.6 * recentSim[i] + 0.4 * favNear[i] + 0.05 * index.recency[i]
                // Unheard songs earn their slots by sitting close to the taste (cold start: any, newest first).
                if (s > (if (cold) 0.0 else 0.25)) discover += Scored(i, id, s)
            }
            val g = if (cold) 0.5 * index.recency[i] + 0.15 * opener + (if (m.fav[i]) 1.0 else 0.0) + 0.4 * favNear[i]
            else 0.45 * pref + 0.3 * fit + 0.35 * rs + (if (!m.heard[i]) 0.08 else 0.0) + 0.1 * index.recency[i] - skipPenalty[i]
            general += Scored(i, id, g)
        }
        val picker = Picker(index, sim, artistCap = 3, albumCap = 2)
        val got = IntArray(5)
        val buckets = listOf(heavy, similar, rediscover, discover)
        buckets.forEachIndexed { b, pool ->
            got[b] = picker.fill(rotate(pool, Recommender.QUOTAS[b] * 2, b), Recommender.QUOTAS[b])
            picker.picked.takeLast(got[b]).forEach { bucketOf[index.ids[it]] = b }
        }
        val generalSorted = general.sortedWith(byScore)
        val generalPool = rotate(generalSorted, Recommender.DAILY_SIZE * 3, 4) + generalSorted.drop(Recommender.DAILY_SIZE * 3).take(600)
        got[4] = picker.fill(generalPool, Recommender.DAILY_SIZE - picker.picked.size)
        val capped = picker.picked.size
        if (picker.picked.size < Recommender.DAILY_SIZE) {
            // Small libraries: drop the caps and, last of all, the two-day rest, before the mix comes up short.
            picker.fill(generalSorted, Recommender.DAILY_SIZE - picker.picked.size, capped = false)
            if (picker.picked.size < Recommender.DAILY_SIZE) {
                val rest = (0 until n).filter { !picker.has(it) }.map { Scored(it, index.ids[it], 0.45 * m.pref(it) + 0.1 * index.recency[it] - (if (m.shunned(it)) 1.0 else 0.0)) }
                picker.fill(rest.sortedWith(byScore), Recommender.DAILY_SIZE - picker.picked.size, capped = false)
            }
        }
        val rel = HashMap<Int, Double>()
        buckets.forEach { pool -> pool.forEach { rel.merge(it.i, it.score, ::max) } }
        // Songs that only got in once the caps were dropped go last, so the mix opens diverse.
        val ordered = flowOrder(index, sim, picker.picked.take(capped), rel = { rel[it] ?: 0.0 }) +
            flowOrder(index, sim, picker.picked.drop(capped), rel = { rel[it] ?: 0.0 })
        val note = "${if (cold) "cold " else ""}loved ${got[0]} like-recent ${got[1]} rediscover ${got[2]} unheard ${got[3]} other ${picker.picked.size - got.take(4).sum()}"
        return ordered to note
    }

    /** The strongest few times [quota] of a bucket, each scaled by a value fixed per (day, song): today's rotation. */
    private fun rotate(pool: List<Scored>, size: Int, bucket: Int): List<Scored> =
        pool.sortedWith(byScore).take(size).map { Scored(it.i, it.id, it.score * (0.8 + 0.4 * unit(daySalt * 31 + bucket, it.id))) }.sortedWith(byScore)

    /** Similarity to what the user played in the last week, weighted by how much they played each seed. */
    private fun recentNeighbours(): DoubleArray {
        val out = DoubleArray(n)
        val weight = HashMap<Int, Double>()
        for (k in m.timeline.indices.reversed()) {
            val e = m.timeline[k]
            if (m.now - e.startedAt > 7 * DAY_MS) break
            val i = m.timelineIdx[k]
            if (i < 0 || m.skipped[k] || e.listenedMs < PlayEvents.MIN_LISTEN_MS) continue
            weight.merge(i, decay(m.now - e.startedAt, 3.0) * (if (e.completed) 1.0 else Listening.ratio(e)), Double::plus)
        }
        val seeds = weight.entries.map { Scored(it.key, index.ids[it.key], it.value) }.sortedWith(byScore).take(12)
        val top = seeds.firstOrNull()?.score ?: return out
        for (s in seeds) {
            val w = 0.5 + 0.5 * s.score / top
            for (nb in sim.around(s.i, 30)) out[nb.i] = max(out[nb.i], w * nb.score)
        }
        return out
    }
}

/** Similarity of every song to the user's likes (the 30 most recently liked), 0 when there are none. */
internal fun likedNeighbours(index: SongIndex, m: Listening, sim: Similarity, favorites: List<Long>? = null): DoubleArray {
    val out = DoubleArray(index.n)
    val seeds = (favorites?.mapNotNull { index.indexOf(it).takeIf { i -> i >= 0 } } ?: (0 until index.n).filter { m.fav[it] }).take(30)
    for (f in seeds) for (nb in sim.around(f, 20)) if (!m.fav[nb.i]) out[nb.i] = max(out[nb.i], nb.score)
    return out
}

/** The Made-for-You row: each candidate mix with a relevance; the best eight that do not repeat each other. */
internal class Mixes(
    private val index: SongIndex,
    private val m: Listening,
    private val sim: Similarity,
    private val now: Long,
    private val zone: ZoneId,
    private val daySalt: Long,
    private val favorites: List<Long>,
) {
    private val n = index.n
    private class Candidate(val mix: Mix, val relevance: Double)
    private val favNear by lazy { likedNeighbours(index, m, sim, favorites) }

    private fun songs(ids: List<Int>) = ids.map { index.songs[it] }

    /** Mix length: 25, but a quarter of a small library (at least 8), so a few dozen songs still give mixes that differ. */
    private val size = (n / 4).coerceIn(8, Recommender.MIX_SIZE)

    private fun pick(pool: List<Scored>, size: Int = this.size, artistCap: Int = 3, albumCap: Int = 2, first: Int? = null): List<Int> {
        val p = Picker(index, sim, artistCap, albumCap)
        first?.let { p.take(it) }
        p.fill(pool.sortedWith(byScore).take(size * 5), size - p.picked.size)
        if (p.picked.size < size) p.fill(pool.sortedWith(byScore), size - p.picked.size, capped = false)
        val rel = pool.associate { it.i to it.score }
        val ordered = flowOrder(index, sim, p.picked) { if (it == first) Double.MAX_VALUE / 4 else rel[it] ?: 0.0 }
        return ordered
    }

    fun build(): List<Mix> {
        val out = ArrayList<Candidate>()
        songRadio()?.let { out += it }
        out += artistRadios()
        liked()?.let { out += it }
        rediscover()?.let { out += it }
        moment()?.let { out += it }
        fresh()?.let { out += it }
        out += genres()
        val accepted = ArrayList<Mix>()
        val sets = ArrayList<Set<Long>>()
        for (c in out.sortedWith { a, b -> val x = b.relevance.compareTo(a.relevance); if (x != 0) x else a.mix.id.compareTo(b.mix.id) }) {
            if (accepted.size >= Recommender.MAX_MIXES) break
            val ids = c.mix.songs.mapTo(HashSet()) { it.id }
            // Near-duplicates: a mix that shares more than half its songs with a better one is dropped.
            if (sets.any { s -> s.count { it in ids }.toDouble() / max(1, min(s.size, ids.size)) > 0.5 }) continue
            accepted += c.mix
            sets += ids
        }
        return accepted
    }

    private fun ok(i: Int) = !m.shunned(i)

    /** "More like what you just played": the song the last session leaned on, and its neighbours. */
    private fun songRadio(): Candidate? {
        var k = m.timeline.size - 1
        while (k >= 0 && (m.skipped[k] || m.timelineIdx[k] < 0 || m.timeline[k].listenedMs < PlayEvents.MIN_LISTEN_MS)) k--
        if (k < 0) return null
        val lastEnd = m.timeline[k].startedAt + m.timeline[k].listenedMs
        if (now - lastEnd > 3 * DAY_MS) return null
        val weight = HashMap<Int, Double>()
        var prevStart = Long.MAX_VALUE
        var order = 0
        while (k >= 0) {
            val e = m.timeline[k]
            if (prevStart != Long.MAX_VALUE && prevStart - (e.startedAt + e.listenedMs) > CoListening.SESSION_GAP_MS) break
            prevStart = e.startedAt
            val i = m.timelineIdx[k]
            if (i >= 0 && !m.skipped[k] && e.listenedMs >= PlayEvents.MIN_LISTEN_MS) {
                val w = (if (e.completed) 1.0 else Listening.ratio(e)) * (if (e.origin == PlayEvents.ORIGIN_USER) 1.25 else 1.0) + 0.3 / (1 + order)
                weight.merge(i, w, Double::plus)
            }
            order++
            k--
        }
        val seed = weight.entries.map { Scored(it.key, index.ids[it.key], it.value) }.sortedWith(byScore).firstOrNull()?.i ?: return null
        if (!ok(seed)) return null
        val pool = sim.around(seed, 80).filter { ok(it.i) }.map {
            Scored(it.i, it.id, it.score * (0.7 + 0.3 * max(0.0, max(m.pref(it.i), m.fit(it.i)))))
        }
        if (pool.size < 7) return null
        val songs = pick(pool, first = seed, artistCap = 4, albumCap = 3)
        val s = index.songs[seed]
        return Candidate(
            Mix("song:${s.id}", s.title, MixKind.Song, songs(songs), reason = MixReason(ReasonKind.SongRadio, listOf(s.title))),
            0.75 + 0.2 * decay(now - lastEnd, 0.5),
        )
    }

    /** Radios for the artists the user plays most: their best songs by the user's own signals, then artists heard alongside. */
    private fun artistRadios(): List<Candidate> {
        val fromHistory = m.artistAff.entries.filter { it.value > 0.15 && (index.byArtist[it.key]?.size ?: 0) >= 3 }
            .sortedWith { a, b -> val c = b.value.compareTo(a.value); if (c != 0) c else a.key.compareTo(b.key) }
        val seeds = if (fromHistory.isNotEmpty()) fromHistory.take(2).map { it.key to it.value }
        else index.byArtist.entries.filter { it.value.size >= 5 }
            .sortedWith { a, b -> val c = b.value.size.compareTo(a.value.size); if (c != 0) c else a.key.compareTo(b.key) }.take(1).map { it.key to 0.0 }
        return seeds.mapNotNull { (artist, aff) -> artistRadio(artist, aff, fromHistory.isNotEmpty()) }
    }

    private fun artistRadio(artist: String, aff: Double, fromHistory: Boolean): Candidate? {
        val own = index.byArtist[artist] ?: return null
        val ownPool = own.filter { ok(it) }.map { i ->
            val s = 0.6 * m.pref(i) + 0.25 * m.lifetime(i) + 0.1 * (m.albumAff[index.album[i]] ?: 0.0) +
                (if (!m.heard[i]) 0.12 else 0.0) + 0.02 * index.recency[i] + (if (index.songs[i].track == 1) 0.01 else 0.0)
            Scored(i, index.ids[i], s + 1.0)
        }
        val ownPick = Picker(index, sim, artistCap = Int.MAX_VALUE, albumCap = 4)
        ownPick.fill(ownPool.sortedWith(byScore), max(4, size * 12 / 25))
        if (ownPick.picked.size < 3) return null
        val likeArtists = sim.artistsLike(artist, m, 5)
        val simPool = ArrayList<Scored>()
        for ((other, s) in likeArtists) {
            val songs = index.byArtist[other] ?: continue
            for (k in 0 until min(songs.size, 200)) {
                val i = songs[k]
                if (!ok(i) || index.artists[i].contains(artist)) continue
                var co = 0.0
                for (p in ownPick.picked) co = max(co, sim.co.sim(i, p))
                simPool += Scored(i, index.ids[i], s * (0.5 + 0.5 * max(0.0, m.pref(i)) + 0.3 * max(0.0, m.fit(i))) + co)
            }
        }
        val simPick = Picker(index, sim, artistCap = 3, albumCap = 2)
        ownPick.picked.forEach { simPick.take(it) }
        simPick.fill(simPool.sortedWith(byScore).take(80), size - ownPick.picked.size)
        val all = simPick.picked
        val rel = HashMap<Int, Double>().apply { ownPool.forEach { put(it.i, it.score) }; simPool.forEach { merge(it.i, it.score * 0.8, ::max) } }
        val ordered = flowOrder(index, sim, all) { rel[it] ?: 0.0 }
        val used = all.flatMap { index.artists[it].toList() }.toSet()
        val others = likeArtists.map { it.first }.filter { it in used }.take(2).map { index.artistName[it] ?: it }
        val name = index.artistName[artist] ?: artist
        val reason = if (fromHistory) MixReason(ReasonKind.ArtistPlays, listOf(name) + others) else MixReason(ReasonKind.ArtistLibrary, listOf(name))
        val display = index.lib.artist(name)?.name ?: name
        return Candidate(Mix("artist:$display", display, MixKind.Artist, songs(ordered), reason = reason), if (fromHistory) 0.55 + 0.35 * aff else 0.4)
    }

    /** The user's likes, best and least recently heard first, with a few songs that sit close to them. */
    private fun liked(): Candidate? {
        if (m.favCount < 5) return null
        val pool = (0 until n).filter { m.fav[it] }.map { i ->
            val rest = min(1.0, m.daysSincePlayed(i).coerceAtMost(365.0) / 14.0)
            Scored(i, index.ids[i], 0.6 + 0.3 * tanh(m.pos[i] / 3.0) - 0.5 * max(0.0, m.skipRate(i) - 0.15) + 0.2 * rest + 0.1 * unit(daySalt * 17, index.ids[i]))
        }
        val p = Picker(index, sim, artistCap = 3, albumCap = 2)
        val likedQuota = max(5, size * 18 / 25)
        p.fill(pool.sortedWith(byScore), likedQuota)
        if (p.picked.size < likedQuota) p.fill(pool.sortedWith(byScore), likedQuota - p.picked.size, capped = false)
        val likedCount = p.picked.size
        val near = (0 until n).filter { !m.fav[it] && favNear[it] > 0.1 && ok(it) && m.pref(it) >= 0.0 }
            .map { Scored(it, index.ids[it], favNear[it] * (0.6 + 0.4 * max(0.0, max(m.pref(it), m.fit(it))))) }
        val added = p.fill(near.sortedWith(byScore).take(60), size - p.picked.size)
        val rel = HashMap<Int, Double>().apply { pool.forEach { put(it.i, it.score) }; near.forEach { put(it.i, it.score * 0.8) } }
        val ordered = flowOrder(index, sim, p.picked) { rel[it] ?: 0.0 }
        val reason = MixReason(if (added > 0) ReasonKind.LikedPlus else ReasonKind.Liked, count = m.favCount)
        if (likedCount < 5) return null
        return Candidate(Mix("favorites", "", MixKind.Favorites, songs(ordered), reason = reason), 0.7 + 0.1 * min(1.0, m.favCount / 30.0))
    }

    /** Songs the user played a lot (or liked) that have gone quiet for a month or more. */
    private fun rediscover(): Candidate? {
        val pool = (0 until n).mapNotNull { i ->
            val days = m.daysSincePlayed(i)
            val life = m.lifetime(i)
            if (!ok(i) || days < 30 || days == Double.MAX_VALUE || life < 0.4 || !(m.plays[i] >= 3 || m.fav[i]) || m.skipRate(i) > 0.35) null
            else Scored(i, index.ids[i], life * min(1.0, 0.5 + days / 120.0) + if (m.fav[i]) 0.2 else 0.0)
        }
        if (pool.size < 5) return null
        return Candidate(Mix("rediscover", "", MixKind.Rediscover, songs(pick(pool)), reason = MixReason(ReasonKind.Rediscover)), 0.62)
    }

    /** What the user plays around this hour (±2 h, last 120 days), weighted by how the listens went, not just counted. */
    private fun moment(): Candidate? {
        val hour = Instant.ofEpochMilli(now).atZone(zone).hour
        val score = HashMap<Int, Double>()
        for (k in m.timeline.indices.reversed()) {
            val e = m.timeline[k]
            if (now - e.startedAt > 120 * DAY_MS) break
            val i = m.timelineIdx[k]
            if (i < 0) continue
            val h = Instant.ofEpochMilli(e.startedAt).atZone(zone).hour
            val d = min((h - hour + 24) % 24, (hour - h + 24) % 24)
            if (d > 2) continue
            val quality = when {
                m.skipped[k] -> -1.0
                e.listenedMs < PlayEvents.MIN_LISTEN_MS -> 0.0
                e.completed -> 1.0
                else -> Listening.ratio(e)
            }
            score.merge(i, decay(now - e.startedAt, 60.0) * (1.0 - d / 3.0) * quality, Double::plus)
        }
        val pool = score.entries.filter { it.value > 0.3 && ok(it.key) }.map { Scored(it.key, index.ids[it.key], it.value) }
        if (pool.size < 6) return null
        return Candidate(
            Mix("moment", "", MixKind.Moment, songs(pick(pool)), momentSlot(hour), MixReason(ReasonKind.Moment)),
            0.6,
        )
    }

    /** Never-played songs, newest first among equals but ranked by how close they sit to the user's taste. */
    private fun fresh(): Candidate? {
        val unheard = (0 until n).filter { !m.heard[it] && !m.fav[it] }
        if (unheard.size < 5) return null
        val newest = unheard.map { Scored(it, index.ids[it], index.recency[it]) }.sortedWith(byScore).take(200)
        val tasteKnown = m.hasHistory || m.favCount > 0
        val pool = newest.mapIndexed { rank, s ->
            val r = 1.0 - rank / 200.0
            Scored(s.i, s.id, if (tasteKnown) 0.45 * max(0.0, m.fit(s.i)) + 0.35 * favNear[s.i] + 0.2 * r else r)
        }
        val reason = MixReason(if (tasteKnown) ReasonKind.FreshTaste else ReasonKind.FreshNewest)
        return Candidate(Mix("fresh", "", MixKind.Fresh, songs(pick(pool)), reason = reason), 0.5)
    }

    /** Genre mixes only for tags that mean something, ranked song by song. */
    private fun genres(): List<Candidate> {
        val withHistory = m.genreAff.entries.filter { it.value > 0.1 && it.key in index.byGenre }
            .sortedWith { a, b -> val c = b.value.compareTo(a.value); if (c != 0) c else a.key.compareTo(b.key) }.map { it.key to it.value }
        val seeds = withHistory.ifEmpty {
            index.byGenre.entries.sortedWith { a, b -> val c = b.value.size.compareTo(a.value.size); if (c != 0) c else a.key.compareTo(b.key) }.map { it.key to 0.0 }
        }.take(2)
        return seeds.mapNotNull { (g, aff) ->
            val songsIn = index.byGenre[g] ?: return@mapNotNull null
            if (songsIn.size < 10) return@mapNotNull null
            val pool = songsIn.filter { ok(it) }.map { i ->
                Scored(i, index.ids[i], 0.55 * m.pref(i) + 0.25 * m.artistScore(i) + 0.1 * (m.albumAff[index.album[i]] ?: 0.0) +
                    (if (!m.heard[i]) 0.1 else 0.0) + 0.02 * index.recency[i] - 0.6 * max(0.0, m.skipRate(i) - 0.15))
            }
            val name = index.genreName[g] ?: g
            val display = index.lib.genre(name)?.name ?: name
            val reason = MixReason(if (withHistory.isNotEmpty()) ReasonKind.GenrePlays else ReasonKind.GenreLibrary, listOf(display))
            Candidate(Mix("genre:$display", display, MixKind.Genre, songs(pick(pool)), reason = reason), if (withHistory.isNotEmpty()) 0.45 + 0.3 * aff else 0.35)
        }
    }

    /** Early morning, midday, afternoon, evening, late night. */
    private fun momentSlot(hour: Int) = when (hour) {
        in 5..10 -> 0
        in 11..13 -> 1
        in 14..17 -> 2
        in 18..22 -> 3
        else -> 4
    }
}

class DailyPin(private val file: File) {
    private var day: LocalDate? = null
    private var ids: List<Long> = emptyList()
    private var loaded = false

    @Synchronized
    fun read(today: LocalDate): List<Long>? {
        if (!loaded) {
            loaded = true
            runCatching {
                val lines = file.readLines()
                day = LocalDate.parse(lines[0])
                ids = lines.getOrNull(1).orEmpty().split(',').mapNotNull { it.toLongOrNull() }
            }
        }
        return ids.takeIf { day == today && it.isNotEmpty() }
    }

    @Synchronized
    fun write(today: LocalDate, songs: List<Song>) {
        val next = songs.map { it.id }
        if (day == today && next == ids) return
        day = today
        ids = next
        runCatching { file.writeText("$today\n${next.joinToString(",")}") }
    }
}
