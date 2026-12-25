package com.novcloud.echo.link

import com.novcloud.echo.data.Song
import com.novcloud.echo.data.UNKNOWN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JiWeiLinkTest {
    private fun song(title: String, artist: String, path: String = "/storage/emulated/0/Music/Tide.flac") = Song(
        7, title, artist, "Album", 1, "", "", 200_000, 1, 1, 2020, 0, path, path.substringBeforeLast('/'), "audio/flac", 1000,
    )

    @Test
    fun recordCarriesProtocolExtras() {
        val s = song("潮汐", "温屿")
        val r = JiWeiLink.listenRecord(s, "com.novcloud.echo")
        assertEquals(
            mapOf(
                "jiwei.v" to 1,
                "jiwei.kind" to "journal",
                "jiwei.source" to "com.novcloud.echo",
                "jiwei.ref" to s.key,
                "jiwei.title" to "听：潮汐 — 温屿",
            ),
            r.extras,
        )
        assertTrue(r.extras["jiwei.v"] is Int)
    }

    @Test
    fun refIsTheStableSongKey() {
        val s = song("Tide", "Ivy Calder", "/storage/emulated/0/Music/Sub/Tide.FLAC")
        assertEquals(s.key, JiWeiLink.listenRecord(s, "x").ref)
        assertTrue(s.key.startsWith("p:"))
        assertEquals(JiWeiLink.listenRecord(s, "x").ref, JiWeiLink.listenRecord(s.copy(id = 99, mediaId = 5), "x").ref)
    }

    @Test
    fun titleWithoutArtistDropsTheDash() {
        assertEquals("听：Tide", JiWeiLink.listenLine("Tide", null))
        assertEquals("听：Tide", JiWeiLink.listenLine("Tide", ""))
        assertEquals("听：Tide", JiWeiLink.listenLine("Tide", "  "))
        assertEquals("听：Tide", JiWeiLink.listenLine("Tide", UNKNOWN))
        assertEquals("听：Tide", JiWeiLink.listenRecord(song("Tide", UNKNOWN), "x").title)
    }

    @Test
    fun titleStaysChineseAndKeepsMultipleArtists() {
        assertEquals("听：Moonlight — Ivy Calder/Otis Fenwick", JiWeiLink.listenLine(" Moonlight ", "Ivy Calder/Otis Fenwick"))
    }

    private class FakeProbe(val resolves: Boolean, val icon: String?) : JiWeiLink.Probe<String> {
        var iconAsked = false
        override fun resolvesRecord() = resolves
        override fun icon(): String? { iconAsked = true; return icon }
    }

    @Test
    fun rowShowsOnlyWhenJiWeiTakesRecordsAndHasAnIcon() {
        assertEquals("jiwei", JiWeiLink.menuIcon(FakeProbe(true, "jiwei")))
        assertNull(JiWeiLink.menuIcon(FakeProbe(true, null)))
        val missing = FakeProbe(false, "jiwei")
        assertNull(JiWeiLink.menuIcon(missing))
        assertFalse(missing.iconAsked)
    }
}
