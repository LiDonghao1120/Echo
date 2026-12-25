package com.novcloud.echo.playback

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaSession
import com.novcloud.echo.BuildConfig
import com.novcloud.echo.EchoApp
import com.novcloud.echo.R
import com.novcloud.echo.diag.DiagLog

/** Reads the app's state into [CarBrowse] and turns its rows into MediaItems with artwork a car may load. */
class CarLibrary(private val context: Context) {
    private val app get() = context.applicationContext as EchoApp
    private val granted = HashSet<String>()

    suspend fun source(): CarBrowse.Source {
        val c = app.container
        val lib = c.library.awaitLoaded()
        val home = c.home.value
        val liked = c.db.favorites().all().mapNotNull { lib.songByKey[it.songKey] }
        val entries = c.db.playlists().allEntries().groupBy { it.playlistId }
        val playlists = c.db.playlists().allPlaylists().sortedByDescending { it.createdAt }.map { p ->
            CarBrowse.Playlist(p.id, p.name, entries[p.id].orEmpty().mapNotNull { lib.songByKey[it.songKey] })
        }
        return CarBrowse.Source(lib, home.daily?.songs.orEmpty(), home.recent, liked, playlists)
    }

    /** Runs [block] off the main thread: a large library's lists and searches take a while. */
    suspend fun <T> off(block: suspend () -> T): T = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { block() }

    fun titles(): CarBrowse.Titles {
        val r = context.resources
        return CarBrowse.Titles(
            home = r.getString(R.string.tab_home),
            daily = r.getString(R.string.mix_daily),
            recent = r.getString(R.string.recently_played),
            liked = r.getString(R.string.liked_songs),
            albums = r.getString(R.string.albums),
            artists = r.getString(R.string.artists),
            playlists = r.getString(R.string.playlists),
            songs = { n -> r.getQuantityString(R.plurals.songs_short, n, n.toString()) },
        )
    }

    fun item(node: CarBrowse.Node): MediaItem {
        val song = node.song
        val meta = MediaMetadata.Builder()
            .setTitle(node.title)
            .setArtist(node.subtitle)
            .setSubtitle(node.subtitle)
            .setArtworkUri(node.art?.let(::artUri))
            .setIsPlayable(node.playable)
            .setIsBrowsable(!node.playable)
            .setMediaType(if (node.playable) MediaMetadata.MEDIA_TYPE_MUSIC else folderType(node.id))
        if (song != null) meta.setAlbumTitle(com.novcloud.echo.data.displayAlbum(song.album)).setDurationMs(song.durationMs)
        if (node.id == CarBrowse.ALBUMS) meta.setExtras(Bundle().apply { putInt(CONTENT_STYLE_BROWSABLE, CONTENT_STYLE_GRID) })
        return MediaItem.Builder().setMediaId(node.id).setMediaMetadata(meta.build()).build()
    }

    /** Lets a car's media browser read the artwork provider; the provider is not exported, so nothing else can. */
    fun grant(browser: MediaSession.ControllerInfo) {
        val pkg = browser.packageName
        if (pkg == context.packageName || pkg == MediaSession.ControllerInfo.LEGACY_CONTROLLER_PACKAGE_NAME || !granted.add(pkg)) return
        runCatching {
            context.grantUriPermission(pkg, Uri.parse("content://$AUTHORITY/"), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        }.onFailure { DiagLog.w(TAG, "artwork grant to $pkg failed", it) }
        DiagLog.i(TAG, "browsing from $pkg")
    }

    private fun folderType(id: String) = when {
        id == CarBrowse.ALBUMS -> MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS
        id == CarBrowse.ARTISTS -> MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS
        id == CarBrowse.PLAYLISTS -> MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS
        id.startsWith("car/album/") -> MediaMetadata.MEDIA_TYPE_ALBUM
        id.startsWith("car/artist/") -> MediaMetadata.MEDIA_TYPE_ARTIST
        id.startsWith("car/playlist/") || id == CarBrowse.DAILY || id == CarBrowse.RECENT || id == CarBrowse.LIKED -> MediaMetadata.MEDIA_TYPE_PLAYLIST
        else -> MediaMetadata.MEDIA_TYPE_FOLDER_MIXED
    }

    companion object {
        private const val TAG = "EchoCar"
        val AUTHORITY = BuildConfig.APPLICATION_ID + ".art"
        private const val CONTENT_STYLE_BROWSABLE = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        private const val CONTENT_STYLE_GRID = 2

        fun artUri(path: String): Uri = Uri.parse("content://$AUTHORITY/$path")
    }
}
