package com.novcloud.echo.playback

import com.novcloud.echo.data.Library
import com.novcloud.echo.data.Names
import com.novcloud.echo.data.Song
import com.novcloud.echo.data.displayAlbum
import com.novcloud.echo.data.displayArtist

/**
 * The library as a car head unit browses it (Android Auto, Android Automotive): four tabs (Home with the daily mix,
 * recently played and liked songs; albums; artists; playlists), each leading to songs. A song row's id carries the list
 * it was picked from, so playing it queues that whole list from that song. Kept free of Android types so the tree can
 * be tested on the JVM; the service turns [Node]s into MediaItems.
 */
object CarBrowse {
    const val ROOT = "car"
    const val HOME = "car/home"
    const val DAILY = "car/daily"
    const val RECENT = "car/recent"
    const val LIKED = "car/liked"
    const val ALBUMS = "car/albums"
    const val ARTISTS = "car/artists"
    const val PLAYLISTS = "car/playlists"
    const val SEARCH = "car/search"
    private const val ALBUM = "car/album/"
    private const val ARTIST = "car/artist/"
    private const val PLAYLIST = "car/playlist/"
    private const val SONG_SEP = '|'

    /** Search results and long lists stop here; a head unit pages through no more than this. */
    const val MAX_SONGS = 500
    const val MAX_SEARCH = 50

    data class Playlist(val id: Long, val name: String, val songs: List<Song>)

    /** What the tree is built from, read from the app's state when a car asks. */
    data class Source(
        val library: Library,
        val daily: List<Song> = emptyList(),
        val recent: List<Song> = emptyList(),
        val liked: List<Song> = emptyList(),
        val playlists: List<Playlist> = emptyList(),
    )

    /** The words the tree shows, in the app's language. */
    data class Titles(
        val home: String,
        val daily: String,
        val recent: String,
        val liked: String,
        val albums: String,
        val artists: String,
        val playlists: String,
        val songs: (Int) -> String,
    )

    /**
     * One row. [art] is a path under the app's artwork provider ("album/12", "song/34"), null for none. A playable row
     * is a song; [song] is set for it.
     */
    data class Node(
        val id: String,
        val title: String,
        val subtitle: String? = null,
        val art: String? = null,
        val playable: Boolean = false,
        val song: Song? = null,
    )

    fun root(t: Titles) = Node(ROOT, t.home)

    /** The rows under [parentId], or null when no such row exists. */
    fun children(parentId: String, src: Source, t: Titles): List<Node>? = when (parentId) {
        ROOT -> listOf(
            Node(HOME, t.home),
            Node(ALBUMS, t.albums),
            Node(ARTISTS, t.artists),
            Node(PLAYLISTS, t.playlists),
        )
        HOME -> listOf(
            Node(DAILY, t.daily, t.songs(src.daily.size), src.daily.firstOrNull()?.let(::songArt)),
            Node(RECENT, t.recent, t.songs(src.recent.size), src.recent.firstOrNull()?.let(::songArt)),
            Node(LIKED, t.liked, t.songs(src.liked.size), src.liked.firstOrNull()?.let(::songArt)),
        )
        ALBUMS -> src.library.albums.map { a -> Node(ALBUM + a.id, displayAlbum(a.title), displayArtist(a.artist), "album/${a.id}") }
        ARTISTS -> src.library.artists.map { a ->
            Node(ARTIST + Names.key(a.name), displayArtist(a.name), t.songs(a.songs.size), a.albums.firstOrNull()?.let { "album/${it.id}" } ?: a.songs.firstOrNull()?.let(::songArt))
        }
        PLAYLISTS -> src.playlists.map { p -> Node(PLAYLIST + p.id, p.name, t.songs(p.songs.size), p.songs.firstOrNull()?.let(::songArt)) }
        else -> songs(parentId, src)?.map { songNode(parentId, it) }
    }

    /** The songs a list row holds, in play order, or null when [parentId] is not a list of songs. */
    fun songs(parentId: String, src: Source): List<Song>? = when {
        parentId == DAILY -> src.daily
        parentId == RECENT -> src.recent
        parentId == LIKED -> src.liked
        parentId.startsWith(ALBUM) -> parentId.removePrefix(ALBUM).toLongOrNull()?.let { src.library.albumById[it] }?.songs
        parentId.startsWith(ARTIST) -> src.library.artistByKey[parentId.removePrefix(ARTIST)]?.songs
        parentId.startsWith(PLAYLIST) -> parentId.removePrefix(PLAYLIST).toLongOrNull()?.let { id -> src.playlists.firstOrNull { it.id == id } }?.songs
        else -> null
    }?.take(MAX_SONGS)

    fun songNode(parentId: String, s: Song) = Node(songId(parentId, s), s.title, displayArtist(s.artist), songArt(s), playable = true, song = s)

    fun songId(parentId: String, s: Song) = "$parentId$SONG_SEP${s.id}"

    /** The list and the song a song row's id names; null for any other id. */
    fun parseSong(id: String): Pair<String, Long>? {
        val at = id.lastIndexOf(SONG_SEP)
        if (at <= 0) return null
        val song = id.substring(at + 1).toLongOrNull() ?: return null
        return id.substring(0, at) to song
    }

    /**
     * What picking [id] plays: the list it came from and where in it to start. A song id from a list that no longer holds
     * that song plays the song alone; an unknown id plays nothing.
     */
    fun queueFor(id: String, src: Source): Pair<List<Song>, Int>? {
        val (parent, songId) = parseSong(id) ?: return songs(id, src)?.takeIf { it.isNotEmpty() }?.let { it to 0 }
        val list = if (parent == SEARCH) null else songs(parent, src)
        val at = list?.indexOfFirst { it.id == songId } ?: -1
        if (list != null && at >= 0) return list to at
        val alone = src.library.songById[songId] ?: return null
        return listOf(alone) to 0
    }

    /** One row by its id, for a head unit that asks for a single item. */
    fun item(id: String, src: Source, t: Titles): Node? {
        if (id == ROOT) return root(t)
        parseSong(id)?.let { (parent, songId) -> return src.library.songById[songId]?.let { songNode(parent, it) } }
        val parent = when {
            id == HOME || id == ALBUMS || id == ARTISTS || id == PLAYLISTS -> ROOT
            id == DAILY || id == RECENT || id == LIKED -> HOME
            id.startsWith(ALBUM) -> ALBUMS
            id.startsWith(ARTIST) -> ARTISTS
            id.startsWith(PLAYLIST) -> PLAYLISTS
            else -> return null
        }
        return children(parent, src, t)?.firstOrNull { it.id == id }
    }

    /** Songs matching [query] (title, artist, album, pinyin), best first, each playing on its own. */
    fun search(query: String, src: Source): List<Node> {
        if (query.isBlank()) return emptyList()
        return src.library.search.query(query).songs.take(MAX_SEARCH).map { songNode(SEARCH, it) }
    }

    /** One page of [items], as a head unit asks for them (page from 0). */
    fun <T> page(items: List<T>, page: Int, pageSize: Int): List<T> {
        if (pageSize <= 0 || pageSize == Int.MAX_VALUE) return items
        val from = page.toLong() * pageSize
        if (page < 0 || from >= items.size) return emptyList()
        return items.subList(from.toInt(), minOf(items.size, (from + pageSize).toInt()))
    }

    private fun songArt(s: Song) = if (s.albumId >= 0 && s.docUri.isEmpty()) "album/${s.albumId}" else "song/${s.id}"
}
