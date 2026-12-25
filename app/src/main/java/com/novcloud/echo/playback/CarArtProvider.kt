package com.novcloud.echo.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.ParcelFileDescriptor
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.novcloud.echo.EchoApp
import com.novcloud.echo.data.ArtRef
import com.novcloud.echo.diag.DiagLog
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileNotFoundException

/**
 * Album art for car head units, which cannot read the app's music files: content://…art/album/<id> and …/song/<id>,
 * drawn once at [SIZE_PX] into the cache and served read-only. Not exported; [CarLibrary.grant] opens it to the browser
 * that asked.
 */
class CarArtProvider : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri) = "image/jpeg"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read only")
        val segments = uri.pathSegments
        val kind = segments.getOrNull(0)
        val id = segments.getOrNull(1)?.toLongOrNull()
        if (segments.size != 2 || id == null || (kind != "album" && kind != "song")) throw FileNotFoundException(uri.toString())
        val context = context ?: throw FileNotFoundException(uri.toString())
        val file = File(File(context.cacheDir, "car_art").apply { mkdirs() }, "${kind}_$id.jpg")
        if (!file.isFile || System.currentTimeMillis() - file.lastModified() > MAX_AGE_MS) {
            val drawn = DiagLog.guard("car artwork $kind $id") { draw(kind, id, file) } ?: false
            if (!drawn) throw FileNotFoundException(uri.toString())
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun draw(kind: String, id: Long, file: File): Boolean {
        val context = context ?: return false
        val lib = (context.applicationContext as EchoApp).container.library.library.value
        val ref: ArtRef = when (kind) {
            "album" -> lib.albumById[id]?.art
            else -> lib.songById[id]?.art
        } ?: return false
        val bitmap = runBlocking {
            withTimeoutOrNull(LOAD_TIMEOUT_MS) {
                val request = ImageRequest.Builder(context).data(ref).size(SIZE_PX).allowHardware(false).build()
                ((context.imageLoader.execute(request) as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
            }
        } ?: return false
        val tmp = File(file.parentFile, "${file.name}.${android.os.Process.myTid()}.tmp")
        tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        return tmp.renameTo(file)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    private companion object {
        const val SIZE_PX = 512
        const val LOAD_TIMEOUT_MS = 5_000L
        const val MAX_AGE_MS = 24 * 60 * 60 * 1000L
    }
}
