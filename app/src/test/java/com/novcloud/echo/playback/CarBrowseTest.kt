package com.novcloud.echo.playback

import com.novcloud.echo.data.Library
import com.novcloud.echo.data.Names
import com.novcloud.echo.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarBrowseTest {
    private val min = 60_000L

    private fun song(id: Long, title: String, artist: String, album: String, albumId: Long, track: Int, doc: String = "") = Song(
        id, title, artist, album, albumId, "", "Pop", 4 * min, track, 1, 2024, id, "/music/$album/$id.flac", "/music/$album", "audio/flac", 1000,
        docUri = doc,
    )

    private val songs = listOf(
        song(1, "Paper Satellites", "Ivy Calder", "Harbor Lights", 10, 1),
        song(2, "Low Tide", "Ivy Calder", "Harbor Lights", 10, 2),
        song(3, "Glass Orchard", "Kira Nox", "Night Ferry", 20, 1),
        song(4, "Cinder Bloom", "Kira Nox", "Night Ferry", 20, 2),
        song(5, "Northern Shore", "Otis Fenwick", "Quiet Engines", 30, 1, doc = "content://tree/5"),
    )
    private val lib = Library.build(songs)
    private fun s(id: Long) = lib.songById.getValue(id)

    private val src = CarBrowse.Source(
        library = lib,
        daily = listOf(s(3), s(1), s(5)),
        recent = listOf(s(2), s(4)),
        liked = listOf(s(1)),
        playlists = listOf(CarBrowse.Playlist(7, "Road Trip", listOf(s(4), s(2), s(5)))),
    )

    private val titles = CarBrowse.Titles("Home", "Daily Mix", "Recently played", "Liked songs", "Albums", "Artists", "Playlists", { "$it songs" })

    @Test fun theRootHasFourTabsAndHomeLeadsToTheMixes() {
        val root = CarBrowse.children(CarBrowse.ROOT, src, titles)!!
        assertEquals(listOf(CarBrowse.HOME, CarBrowse.ALBUMS, CarBrowse.ARTISTS, CarBrowse.PLAYLISTS), root.map { it.id })
        assertTrue(root.none { it.playable })
        val home = CarBrowse.children(CarBrowse.HOME, src, titles)!!
        assertEquals(listOf("Daily Mix", "Recently played", "Liked songs"), home.map { it.title })
        assertEquals(listOf("3 songs", "2 songs", "1 songs"), home.map { it.subtitle })
        assertEquals("album/20", home[0].art)
    }

    @Test fun everyListEndsInPlayableSongsInItsOwnOrder() {
        val daily = CarBrowse.children(CarBrowse.DAILY, src, titles)!!
        assertEquals(listOf(3L, 1L, 5L), daily.map { it.song!!.id })
        assertTrue(daily.all { it.playable })
        assertEquals("Kira Nox", daily[0].subtitle)
        assertEquals("song/5", daily[2].art)

        val albums = CarBrowse.children(CarBrowse.ALBUMS, src, titles)!!
        assertEquals(lib.albums.map { it.title }, albums.map { it.title })
        val harbor = albums.first { it.title == "Harbor Lights" }
        assertEquals(listOf("Paper Satellites", "Low Tide"), CarBrowse.children(harbor.id, src, titles)!!.map { it.title })

        val artists = CarBrowse.children(CarBrowse.ARTISTS, src, titles)!!
        val kira = artists.first { it.title == "Kira Nox" }
        assertEquals("2 songs", kira.subtitle)
        assertEquals(setOf(3L, 4L), CarBrowse.children(kira.id, src, titles)!!.map { it.song!!.id }.toSet())

        val playlists = CarBrowse.children(CarBrowse.PLAYLISTS, src, titles)!!
        assertEquals("Road Trip", playlists.single().title)
        assertEquals(listOf(4L, 2L, 5L), CarBrowse.children(playlists.single().id, src, titles)!!.map { it.song!!.id })
    }

    @Test fun pickingASongQueuesTheListItCameFrom() {
        val row = CarBrowse.children(CarBrowse.DAILY, src, titles)!![1]
        val (queue, start) = CarBrowse.queueFor(row.id, src)!!
        assertEquals(listOf(3L, 1L, 5L), queue.map { it.id })
        assertEquals(1, start)

        val album = "car/album/20"
        val albumRow = CarBrowse.children(album, src, titles)!![1]
        assertEquals(4L to 1, CarBrowse.queueFor(albumRow.id, src)!!.let { it.first[it.second].id to it.second })
    }

    @Test fun aSongTheListNoLongerHoldsPlaysAloneAndUnknownIdsPlayNothing() {
        val stale = CarBrowse.songId(CarBrowse.LIKED, s(4))
        assertEquals(listOf(4L) to 0, CarBrowse.queueFor(stale, src)!!.let { it.first.map { s -> s.id } to it.second })
        assertNull(CarBrowse.queueFor("car/liked|999", src))
        assertNull(CarBrowse.queueFor("car/nowhere", src))
        assertNull(CarBrowse.children("car/nowhere", src, titles))
        assertNull(CarBrowse.children("car/album/999", src, titles))
        assertNull(CarBrowse.parseSong("car/daily"))
        assertNull(CarBrowse.parseSong("|3"))
        assertEquals("car/artist/a|b" to 3L, CarBrowse.parseSong("car/artist/a|b|3"))
    }

    @Test fun anArtistWhoseNameHoldsTheSeparatorStillWorks() {
        val odd = Library.build(songs + song(6, "Signal", "AC|DC Tribute", "Static", 40, 1))
        val src2 = src.copy(library = odd)
        val row = CarBrowse.children(CarBrowse.ARTISTS, src2, titles)!!.first { it.title == "AC|DC Tribute" }
        assertEquals("car/artist/" + Names.key("AC|DC Tribute"), row.id)
        val song = CarBrowse.children(row.id, src2, titles)!!.single()
        assertEquals(6L, CarBrowse.queueFor(song.id, src2)!!.first.single().id)
    }

    @Test fun singleItemsResolveToTheSameRowsAsTheirLists() {
        for (id in listOf(CarBrowse.HOME, CarBrowse.DAILY, CarBrowse.ALBUMS, "car/album/10", "car/playlist/7")) {
            val node = CarBrowse.item(id, src, titles)
            assertNotNull(id, node)
            assertEquals(id, node!!.id)
            assertFalse(node.playable)
        }
        val song = CarBrowse.item(CarBrowse.songId(CarBrowse.RECENT, s(4)), src, titles)!!
        assertTrue(song.playable)
        assertEquals("Cinder Bloom", song.title)
        assertEquals("Home", CarBrowse.item(CarBrowse.ROOT, src, titles)!!.title)
        assertNull(CarBrowse.item("car/album/999", src, titles))
    }

    @Test fun searchFindsSongsThatPlayOnTheirOwn() {
        val hits = CarBrowse.search("tide", src)
        assertEquals(listOf("Low Tide"), hits.map { it.title })
        assertEquals(listOf(2L) to 0, CarBrowse.queueFor(hits.single().id, src)!!.let { it.first.map { s -> s.id } to it.second })
        assertEquals(setOf(3L, 4L), CarBrowse.search("kira", src).map { it.song!!.id }.toSet())
        assertTrue(CarBrowse.search("  ", src).isEmpty())
    }

    @Test fun pagesSliceTheList() {
        val items = (0 until 25).toList()
        assertEquals((0 until 10).toList(), CarBrowse.page(items, 0, 10))
        assertEquals((20 until 25).toList(), CarBrowse.page(items, 2, 10))
        assertTrue(CarBrowse.page(items, 3, 10).isEmpty())
        assertEquals(items, CarBrowse.page(items, 0, Int.MAX_VALUE))
        assertTrue(CarBrowse.page(items, -1, 10).isEmpty())
    }
}
