package com.novcloud.echo.domain

import com.novcloud.echo.data.Library
import com.novcloud.echo.data.Names
import com.novcloud.echo.data.Song
import com.novcloud.echo.data.UNKNOWN
import com.novcloud.echo.data.db.PlayEvent
import com.novcloud.echo.data.db.PlayEvents
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

/*
 * On-device taste model for the home page (v0.14). Everything here is computed from the user's own library, listening
 * history and likes; nothing is fetched. See .local/NOTES.md "v0.14.0" for the design and where each idea comes from.
 *
 *  - SongIndex:   per-song keys (artists, folded album, meaningful genre, folder, year) and content similarity.
 *  - Listening:   per-song positive / negative evidence with time decay, smoothed skip rate, likes, affinities.
 *  - CoListening: item-item similarity from songs played near each other in the same session (top-K per song).
 *  - Similarity:  co-listening first, content (album, artist, genre, year, folder) as the fallback for cold songs.
 *
 * Every ranking sorts on values computed beforehand and breaks ties by song id, so a sort never sees two answers.
 */

internal const val DAY_MS = 86_400_000L
internal const val HOUR_MS = 3_600_000L

/** A value in [0, 1) fixed by (salt, id): rotation and tie-breaking that does not move when other songs come and go. */
internal fun unit(salt: Long, id: Long): Double {
    var z = salt * -0x61c8864680b583ebL + id
    z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
    z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
    z = z xor (z ushr 31)
    return (z ushr 11) * (1.0 / (1L shl 53))
}

internal fun decay(ageMs: Long, halfLifeDays: Double): Double = 0.5.pow(ageMs.coerceAtLeast(0) / (halfLifeDays * DAY_MS))

/** A song position in [SongIndex] with a precomputed score; order = score high to low, then song id. */
internal class Scored(val i: Int, val id: Long, val score: Double)

internal val byScore: Comparator<Scored> = Comparator { a, b ->
    val c = b.score.compareTo(a.score)
    if (c != 0) c else a.id.compareTo(b.id)
}

internal class SongIndex private constructor(val lib: Library) {
    val songs: List<Song> = lib.songs
    val n = songs.size
    private val pos = HashMap<Long, Int>(n * 2)
    val ids = LongArray(n) { songs[it].id }
    val artists: Array<Array<String>>
    val album = LongArray(n)
    /** Normalized genre key, or "" when the tag says nothing useful (blank, "Other", one genre for nearly everything). */
    val genre: Array<String>
    val genreName = HashMap<String, String>()
    val year = IntArray(n)
    /** 1 = the most recently added song, 0 = the oldest. */
    val recency = DoubleArray(n)
    val byArtist: Map<String, IntArray>
    val byAlbum: Map<Long, IntArray>
    val byGenre: Map<String, IntArray>
    val byFolder: Map<String, IntArray>
    val artistName = HashMap<String, String>()

    init {
        val artistLists = HashMap<String, MutableList<Int>>()
        val albumLists = HashMap<Long, MutableList<Int>>()
        val genreLists = HashMap<String, MutableList<Int>>()
        val folderLists = HashMap<String, MutableList<Int>>()
        val rawGenre = arrayOfNulls<String>(n)
        artists = Array(n) { i ->
            val s = songs[i]
            pos[s.id] = i
            s.artists.mapNotNull { a ->
                val k = Names.key(a)
                if (k.isEmpty() || k == UNKNOWN) null else { artistName.putIfAbsent(k, a); k }
            }.distinct().toTypedArray()
        }
        for (i in 0 until n) {
            val s = songs[i]
            artists[i].forEach { artistLists.getOrPut(it) { ArrayList() }.add(i) }
            album[i] = lib.albumById[s.albumId]?.id ?: s.albumId
            albumLists.getOrPut(album[i]) { ArrayList() }.add(i)
            val g = if (s.genre.isBlank()) "" else Names.key(s.genre)
            rawGenre[i] = g
            if (g.isNotEmpty()) { genreLists.getOrPut(g) { ArrayList() }.add(i); genreName.putIfAbsent(g, s.genre) }
            year[i] = s.year
            if (s.folder.isNotEmpty()) folderLists.getOrPut(s.folder) { ArrayList() }.add(i)
        }
        val useful = genreLists.filter { (k, l) -> meaningfulGenre(k, l.size, n) }
        genre = Array(n) { i -> rawGenre[i]?.takeIf { it in useful } ?: "" }
        val order = (0 until n).sortedWith { a, b ->
            val c = songs[a].dateAdded.compareTo(songs[b].dateAdded)
            if (c != 0) c else ids[a].compareTo(ids[b])
        }
        order.forEachIndexed { rank, i -> recency[i] = if (n > 1) rank.toDouble() / (n - 1) else 1.0 }
        byArtist = artistLists.mapValues { it.value.toIntArray() }
        byAlbum = albumLists.mapValues { it.value.toIntArray() }
        byGenre = useful.mapValues { it.value.toIntArray() }
        byFolder = folderLists.mapValues { it.value.toIntArray() }
    }

    fun indexOf(id: Long): Int = pos[id] ?: -1

    fun sharesArtist(a: Int, b: Int): Boolean {
        val x = artists[a]
        val y = artists[b]
        for (k in x) for (m in y) if (k == m) return true
        return false
    }

    fun primaryArtist(i: Int): String = artists[i].firstOrNull() ?: ""

    /** Metadata-only similarity in [0, 1]: what is left to go on for songs that were never played next to each other. */
    fun contentSim(a: Int, b: Int): Double {
        if (a == b) return 1.0
        var s = 0.0
        val sameAlbum = album[a] == album[b]
        if (sameAlbum) s += 0.45
        if (sharesArtist(a, b)) s += 0.4
        if (genre[a].isNotEmpty() && genre[a] == genre[b]) s += 0.2
        if (year[a] > 0 && year[b] > 0) {
            val d = abs(year[a] - year[b])
            if (d <= 2) s += 0.08 else if (d <= 5) s += 0.04
        }
        if (!sameAlbum && songs[a].folder.isNotEmpty() && songs[a].folder == songs[b].folder) s += 0.12
        return min(1.0, s)
    }

    companion object {
        @Volatile private var cached: SongIndex? = null

        /** The index of the last library is reused until a scan publishes a new one. */
        fun of(lib: Library): SongIndex = cached?.takeIf { it.lib === lib } ?: SongIndex(lib).also { cached = it }

        private val JUNK = setOf(
            "other", "others", "unknown", "unknown genre", "misc", "miscellaneous", "genre", "none", "default", "music", "various",
            "general", "undefined", "unclassified", "unsorted", "n/a", "na", "null", "-", "<unknown>", "未知", "其他", "其它", "未分类",
            "流派", "音乐", "默认", "无", "其他流派",
        )

        /** A genre tag worth a mix: a real word, enough songs, and not one tag that covers most of the library. */
        fun meaningfulGenre(key: String, count: Int, librarySize: Int): Boolean {
            val k = key.lowercase().trim()
            if (k.isEmpty() || k in JUNK || k.all { it.isDigit() || it == '(' || it == ')' || it == ' ' }) return false
            if (count < 5) return false
            return librarySize < 40 || count <= librarySize * 0.6
        }
    }
}

/**
 * What the history says about each song. A listen adds evidence for the song (more when it played through, more again
 * when the user picked it), a skip adds evidence against it; both fade with a 30-day half-life. Quick skips (rows
 * under 10 s, written since v0.14) and skips inferred for older rows count; stops and the end of a session do not.
 */
internal class Listening(val index: SongIndex, events: List<PlayEvent>, val now: Long, favorites: Collection<Long>) {
    private val n = index.n
    val pos = DoubleArray(n)
    val neg = DoubleArray(n)
    /** Slow-fading (180 days) evidence: what the user loved over the long run, for rediscovery. */
    val life = DoubleArray(n)
    val plays = IntArray(n)
    val skips = IntArray(n)
    val lastPlayed = LongArray(n) { Long.MIN_VALUE }
    val heard = BooleanArray(n)
    val fav = BooleanArray(n)
    val artistAff = HashMap<String, Double>()
    val albumAff = HashMap<Long, Double>()
    val genreAff = HashMap<String, Double>()

    /** Events of library songs in time order, with whether each one was a skip. */
    val timeline: List<PlayEvent>
    val timelineIdx: IntArray
    val skipped: BooleanArray
    var listens = 0; private set
    var skipCount = 0; private set
    var userPicked = 0; private set
    var favCount = 0; private set

    init {
        favorites.forEach { id -> index.indexOf(id).takeIf { it >= 0 }?.let { if (!fav[it]) { fav[it] = true; favCount++ } } }
        val sorted = events.asSequence().filter { it.startedAt <= now }.sortedWith(EVENT_ORDER).toList()
        val idx = IntArray(sorted.size) { index.indexOf(sorted[it].songId) }
        val skip = BooleanArray(sorted.size)
        for (k in sorted.indices) {
            val e = sorted[k]
            skip[k] = isSkip(e, sorted.getOrNull(k + 1))
            val i = idx[k]
            if (i < 0) continue
            heard[i] = true
            val age = now - e.startedAt
            if (skip[k]) {
                skips[i]++
                skipCount++
                val quick = if (e.listenedMs < 3_000) 0.6 else 1.0
                val picked = if (e.origin == PlayEvents.ORIGIN_USER) 0.5 else 1.0
                neg[i] += decay(age, 30.0) * quick * picked
                continue
            }
            if (e.listenedMs < PlayEvents.MIN_LISTEN_MS) continue
            listens++
            val ratio = ratio(e)
            var w = if (e.completed) 1.0 else 0.25 + 0.75 * ratio
            if (e.origin == PlayEvents.ORIGIN_USER) { w *= 1.25; userPicked++ }
            pos[i] += decay(age, 30.0) * w
            life[i] += decay(age, 180.0) * w
            if (e.completed || e.listenedMs >= 30_000) plays[i]++
            if (e.startedAt > lastPlayed[i]) lastPlayed[i] = e.startedAt
        }
        timeline = sorted
        timelineIdx = idx
        skipped = skip

        val artistSum = HashMap<String, Double>()
        val albumSum = HashMap<Long, Double>()
        val genreSum = HashMap<String, Double>()
        for (i in 0 until n) {
            val e = evidence(i)
            if (e == 0.0) continue
            index.artists[i].forEachIndexed { j, a -> artistSum.merge(a, if (j == 0) e else e * 0.5, Double::plus) }
            albumSum.merge(index.album[i], e, Double::plus)
            if (index.genre[i].isNotEmpty()) genreSum.merge(index.genre[i], e, Double::plus)
        }
        artistSum.forEach { (k, v) -> artistAff[k] = tanh(v / 6.0) }
        albumSum.forEach { (k, v) -> albumAff[k] = tanh(v / 4.0) }
        genreSum.forEach { (k, v) -> genreAff[k] = tanh(v / 10.0) }
    }

    /** Net decayed evidence for a song, a like counting as a couple of full listens. */
    private fun evidence(i: Int): Double = pos[i] - 1.2 * neg[i] + if (fav[i]) 2.0 else 0.0

    val hasHistory: Boolean get() = listens > 0 || skipCount > 0

    /** How much the user likes this song now, about −1 … 1.8 (a like is a strong prior: +0.8 on top of the listening, and never below 0.45). */
    fun pref(i: Int): Double {
        val heardScore = tanh((pos[i] - 1.2 * neg[i]) / 2.5)
        return if (fav[i]) max(0.45, heardScore + 0.8) else heardScore
    }

    /** Long-run love, 0 … 1, for songs that have gone quiet. */
    fun lifetime(i: Int): Double = tanh(life[i] / 3.0)

    /** Skip rate with a Beta(0.6, 3.4) prior: two skips out of two is 0.43, not 100 %. */
    fun skipRate(i: Int): Double = (skips[i] + 0.6) / (plays[i] + skips[i] + 4.0)

    /** Skipped often enough that it should not be offered again for a while. */
    fun shunned(i: Int): Boolean = skips[i] >= 2 && skipRate(i) > 0.5 && !fav[i]

    fun artistScore(i: Int): Double {
        var best = 0.0
        var any = false
        for (a in index.artists[i]) {
            val v = artistAff[a] ?: continue
            if (!any || v > best) { best = v; any = true }
        }
        return best
    }

    /** How well the song's artist, album and genre fit what the user plays: the content side of the taste. */
    fun fit(i: Int): Double = 0.55 * artistScore(i) + 0.25 * (albumAff[index.album[i]] ?: 0.0) +
        0.2 * (if (index.genre[i].isEmpty()) 0.0 else genreAff[index.genre[i]] ?: 0.0)

    fun daysSincePlayed(i: Int): Double = if (lastPlayed[i] == Long.MIN_VALUE) Double.MAX_VALUE else (now - lastPlayed[i]).toDouble() / DAY_MS

    companion object {
        val EVENT_ORDER: Comparator<PlayEvent> = Comparator { a, b ->
            val c = a.startedAt.compareTo(b.startedAt)
            if (c != 0) c else a.id.compareTo(b.id).let { if (it != 0) it else a.songId.compareTo(b.songId) }
        }

        fun ratio(e: PlayEvent): Double = if (e.songDurationMs > 0) min(1.0, e.listenedMs.toDouble() / e.songDurationMs) else 0.5

        /**
         * A skip: it did not play through and stopped early (under 30 s or a quarter of the song), and the user moved
         * on. Rows since v0.14 say how they ended; for older rows "moved on" means the next song started within a
         * minute and a half of this one stopping (as ListenBrainz marks skips from the gap to the next listen), so the
         * last song of an evening is not taken for a skip.
         */
        fun isSkip(e: PlayEvent, next: PlayEvent?): Boolean {
            if (e.completed) return false
            val early = e.listenedMs < 30_000 || ratio(e) < 0.25
            if (!early) return false
            return when (e.ending) {
                PlayEvents.END_SKIPPED -> true
                PlayEvents.END_THROUGH, PlayEvents.END_STOPPED, PlayEvents.END_ERROR -> false
                else -> next != null && next.startedAt - (e.startedAt + e.listenedMs) < 90_000
            }
        }
    }
}

/**
 * Item-item similarity from the user's own sessions (ListenBrainz "similar recordings", on one person's history):
 * a session breaks after 30 minutes of silence; each listen pairs with the next four (closer pairs count more),
 * skipped listens are left out, one session adds at most one to a pair, and old sessions fade (90-day half-life).
 * Pairs are normalized like cosine with a shrinkage term (co / sqrt(n_a n_b) × c / (c + 2)), so a single
 * accidental neighbour does not outrank a pair heard together many times. Only the top [K] neighbours are kept.
 */
internal class CoListening(private val index: SongIndex, model: Listening, now: Long) {
    private val nbr = arrayOfNulls<IntArray>(index.n)
    private val nbrSim = arrayOfNulls<FloatArray>(index.n)
    var pairs = 0; private set
    var songsWithNeighbours = 0; private set

    init {
        val n = index.n.toLong()
        val occ = DoubleArray(index.n)
        val co = HashMap<Long, DoubleArray>()
        val sessionPairs = HashMap<Long, Double>()
        val window = ArrayList<Int>()
        val windowW = ArrayList<Double>()
        var lastEnd = Long.MIN_VALUE
        val tl = model.timeline
        val from = max(0, tl.size - MAX_EVENTS)
        fun flush() {
            for ((k, w) in sessionPairs) {
                val v = co.getOrPut(k) { DoubleArray(2) }
                v[0] += w
                v[1] += 1.0
            }
            sessionPairs.clear()
            window.clear()
            windowW.clear()
        }
        for (k in from until tl.size) {
            val e = tl[k]
            val i = model.timelineIdx[k]
            if (now - e.startedAt > MAX_AGE_MS) continue
            if (lastEnd != Long.MIN_VALUE && e.startedAt - lastEnd > SESSION_GAP_MS) flush()
            lastEnd = max(lastEnd, e.startedAt + e.listenedMs)
            if (i < 0 || model.skipped[k] || e.listenedMs < PlayEvents.MIN_LISTEN_MS) continue
            val d = decay(now - e.startedAt, 90.0)
            occ[i] += d
            val size = window.size
            for (back in 1..min(WINDOW, size)) {
                val j = window[size - back]
                if (j == i) continue
                val a = min(i, j).toLong()
                val b = max(i, j).toLong()
                val w = sqrt(d * windowW[size - back]) / back
                sessionPairs.merge(a * n + b, min(1.0, w), ::max)
            }
            window += i
            windowW += d
        }
        flush()
        pairs = co.size
        val lists = HashMap<Int, MutableList<Scored>>()
        for ((key, v) in co) {
            val a = (key / n).toInt()
            val b = (key % n).toInt()
            val denom = sqrt(occ[a] * occ[b])
            if (denom <= 0.0) continue
            val sim = min(1.0, v[0] / denom) * (v[1] / (v[1] + 2.0))
            if (sim < 0.02 || sim.isNaN()) continue
            lists.getOrPut(a) { ArrayList() }.add(Scored(b, index.ids[b], sim))
            lists.getOrPut(b) { ArrayList() }.add(Scored(a, index.ids[a], sim))
        }
        for ((i, l) in lists) {
            val top = l.sortedWith(byScore).take(K)
            nbr[i] = IntArray(top.size) { top[it].i }
            nbrSim[i] = FloatArray(top.size) { top[it].score.toFloat() }
        }
        songsWithNeighbours = lists.size
    }

    fun sim(a: Int, b: Int): Double {
        val l = nbr[a] ?: return 0.0
        for (k in l.indices) if (l[k] == b) return nbrSim[a]!![k].toDouble()
        return 0.0
    }

    fun neighbours(a: Int): List<Scored> {
        val l = nbr[a] ?: return emptyList()
        val s = nbrSim[a]!!
        return List(l.size) { Scored(l[it], index.ids[l[it]], s[it].toDouble()) }
    }

    companion object {
        const val K = 25
        const val WINDOW = 4
        const val SESSION_GAP_MS = 30 * 60_000L
        const val MAX_EVENTS = 20_000
        const val MAX_AGE_MS = 730 * DAY_MS
    }
}

/** Co-listening first; content similarity fills in, more weakly, where the history has nothing to say. */
internal class Similarity(val index: SongIndex, val co: CoListening) {
    fun pair(a: Int, b: Int): Double {
        if (a == b) return 1.0
        val c = co.sim(a, b)
        return c + 0.5 * index.contentSim(a, b) * (1.0 - c)
    }

    /** The songs most like [a]: its co-listened neighbours plus same album / artist / folder / genre candidates. */
    fun around(a: Int, limit: Int = 40): List<Scored> {
        val seen = HashSet<Int>()
        val out = ArrayList<Scored>()
        fun add(b: Int) {
            if (b == a || !seen.add(b)) return
            val s = pair(a, b)
            if (s > 0.05) out += Scored(b, index.ids[b], s)
        }
        co.neighbours(a).forEach { add(it.i) }
        index.byAlbum[index.album[a]]?.let { l -> for (k in 0 until min(l.size, 200)) add(l[k]) }
        for (art in index.artists[a]) index.byArtist[art]?.let { l -> for (k in 0 until min(l.size, 200)) add(l[k]) }
        index.byFolder[index.songs[a].folder]?.let { l -> for (k in 0 until min(l.size, 120)) add(l[k]) }
        if (out.size < limit && index.genre[a].isNotEmpty()) {
            val l = index.byGenre.getValue(index.genre[a])
            // A spread-out sample of a big genre, the same songs every time.
            val step = max(1, l.size / 150)
            var k = (unit(7, index.ids[a]) * step).toInt()
            while (k < l.size) { add(l[k]); k += step }
        }
        return out.sortedWith(byScore).take(limit)
    }

    /**
     * Artists like [artist]: artists whose songs the user plays next to this artist's (summed co-listening of their
     * songs), then artists sharing its meaningful genres (Jaccard over genre sets) as the fallback.
     */
    fun artistsLike(artist: String, model: Listening, limit: Int): List<Pair<String, Double>> {
        val own = index.byArtist[artist] ?: return emptyList()
        val coScore = HashMap<String, Double>()
        for (i in own) for (nb in co.neighbours(i)) {
            for (b in index.artists[nb.i]) if (b != artist) coScore.merge(b, nb.score, Double::plus)
        }
        val coTop = coScore.values.maxOrNull() ?: 0.0
        val myGenres = own.map { index.genre[it] }.filter { it.isNotEmpty() }.toSet()
        val genreScore = HashMap<String, Double>()
        if (myGenres.isNotEmpty()) {
            val counts = HashMap<String, HashSet<String>>()
            for (g in myGenres) index.byGenre[g]?.forEach { i -> index.artists[i].forEach { a -> if (a != artist) counts.getOrPut(a) { HashSet() }.add(g) } }
            for ((a, gs) in counts) {
                val theirs = index.byArtist[a]?.mapTo(HashSet()) { index.genre[it] }?.filter { it.isNotEmpty() }?.size ?: 0
                val union = myGenres.size + theirs - gs.size
                if (union > 0) genreScore[a] = gs.size.toDouble() / union
            }
        }
        val all = HashSet<String>().apply { addAll(coScore.keys); addAll(genreScore.keys) }
        return all.mapNotNull { a ->
            val aff = model.artistAff[a] ?: 0.0
            if (aff < -0.3) return@mapNotNull null
            val s = (if (coTop > 0) (coScore[a] ?: 0.0) / coTop else 0.0) + 0.35 * (genreScore[a] ?: 0.0) + 0.15 * max(0.0, aff)
            if (s <= 0.05) null else Triple(a, s, a)
        }.sortedWith { x, y -> val c = y.second.compareTo(x.second); if (c != 0) c else x.third.compareTo(y.third) }
            .take(limit).map { it.first to it.second }
    }
}

/**
 * Greedy maximal-marginal-relevance picking (Carbonell & Goldstein 1998): each step takes the candidate with the best
 * λ·relevance − (1−λ)·(similarity to what is already picked), under hard caps per artist and per album.
 */
internal class Picker(
    private val index: SongIndex,
    private val sim: Similarity,
    private val artistCap: Int,
    private val albumCap: Int,
    private val lambda: Double = 0.75,
) {
    val picked = ArrayList<Int>()
    private val taken = HashSet<Int>()
    private val perArtist = HashMap<String, Int>()
    private val perAlbum = HashMap<Long, Int>()

    fun has(i: Int) = i in taken

    private fun fits(i: Int): Boolean {
        val a = index.primaryArtist(i)
        return (a.isEmpty() || (perArtist[a] ?: 0) < artistCap) && (perAlbum[index.album[i]] ?: 0) < albumCap
    }

    fun take(i: Int) {
        if (!taken.add(i)) return
        picked += i
        index.primaryArtist(i).takeIf { it.isNotEmpty() }?.let { perArtist.merge(it, 1, Int::plus) }
        perAlbum.merge(index.album[i], 1, Int::plus)
    }

    /** Takes up to [quota] songs from [pool] (relevance in [Scored.score], any scale); returns how many it took. */
    fun fill(pool: List<Scored>, quota: Int, capped: Boolean = true): Int {
        val cand = pool.filter { !has(it.i) }
        if (cand.isEmpty() || quota <= 0) return 0
        val top = cand.maxOf { it.score }.takeIf { it > 0 } ?: 1.0
        val rel = DoubleArray(cand.size) { cand[it].score / top }
        val redundancy = DoubleArray(cand.size)
        for (c in cand.indices) for (p in picked.takeLast(30)) redundancy[c] = max(redundancy[c], sim.pair(cand[c].i, p))
        val used = BooleanArray(cand.size)
        var got = 0
        while (got < quota) {
            var best = -1
            var bestV = 0.0
            for (c in cand.indices) {
                if (used[c] || has(cand[c].i) || (capped && !fits(cand[c].i))) continue
                val v = lambda * rel[c] - (1 - lambda) * redundancy[c]
                if (best < 0 || v > bestV || (v == bestV && cand[c].id < cand[best].id)) { best = c; bestV = v }
            }
            if (best < 0) break
            used[best] = true
            val i = cand[best].i
            take(i)
            got++
            for (c in cand.indices) if (!used[c]) redundancy[c] = max(redundancy[c], sim.pair(cand[c].i, i))
        }
        return got
    }
}

/**
 * Orders a mix for listening: opens with its strongest song, then each next song is the best mix of "close to the one
 * before" and "strong in its own right", avoiding the same artist twice in a row when there is a choice.
 */
internal fun flowOrder(index: SongIndex, sim: Similarity, songs: List<Int>, rel: (Int) -> Double): List<Int> {
    if (songs.size <= 2) return songs
    val r = DoubleArray(songs.size) { rel(songs[it]) }
    val top = r.maxOrNull()?.takeIf { it > 0 } ?: 1.0
    for (k in r.indices) r[k] /= top
    val used = BooleanArray(songs.size)
    val out = ArrayList<Int>(songs.size)
    var cur = r.indices.maxWith { a, b -> val c = r[a].compareTo(r[b]); if (c != 0) c else index.ids[songs[b]].compareTo(index.ids[songs[a]]) }
    while (true) {
        used[cur] = true
        out += songs[cur]
        var best = -1
        var bestV = 0.0
        for (k in songs.indices) {
            if (used[k]) continue
            val same = index.primaryArtist(songs[k]).let { it.isNotEmpty() && it == index.primaryArtist(songs[cur]) }
            val v = 0.5 * sim.pair(songs[cur], songs[k]) + 0.5 * r[k] - if (same) 0.35 else 0.0
            if (best < 0 || v > bestV || (v == bestV && index.ids[songs[k]] < index.ids[songs[best]])) { best = k; bestV = v }
        }
        if (best < 0) break
        cur = best
    }
    return out
}
