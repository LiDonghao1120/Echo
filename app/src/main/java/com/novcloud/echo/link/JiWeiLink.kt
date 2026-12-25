package com.novcloud.echo.link

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import com.novcloud.echo.data.Song
import com.novcloud.echo.data.UNKNOWN
import com.novcloud.echo.diag.DiagLog

/** JiWei Link v1: Echo only sends, from the song menu, one diary line per song. */
object JiWeiLink {
    const val PACKAGE = "com.novcloud.life"
    const val ACTION_RECORD = "com.novcloud.life.action.RECORD"
    const val VERSION = 1

    const val EXTRA_VERSION = "jiwei.v"
    const val EXTRA_KIND = "jiwei.kind"
    const val EXTRA_SOURCE = "jiwei.source"
    const val EXTRA_REF = "jiwei.ref"
    const val EXTRA_TITLE = "jiwei.title"

    data class Record(val kind: String, val source: String, val ref: String, val title: String) {
        val extras: Map<String, Any>
            get() = linkedMapOf(
                EXTRA_VERSION to VERSION,
                EXTRA_KIND to kind,
                EXTRA_SOURCE to source,
                EXTRA_REF to ref,
                EXTRA_TITLE to title,
            )
    }

    /** The line lands in JiWei's diary, so it stays Chinese whatever language Echo shows. */
    fun listenLine(title: String, artist: String?): String {
        val a = artist?.trim()?.takeUnless { it.isEmpty() || it == UNKNOWN }
        return if (a == null) "听：${title.trim()}" else "听：${title.trim()} — $a"
    }

    fun listenRecord(song: Song, source: String) =
        Record(kind = "journal", source = source, ref = song.key, title = listenLine(song.title, song.artist))

    fun intent(record: Record): Intent = Intent(ACTION_RECORD).setPackage(PACKAGE).apply {
        record.extras.forEach { (k, v) ->
            when (v) {
                is Int -> putExtra(k, v)
                is String -> putExtra(k, v)
            }
        }
    }

    /** What the menu row needs: nothing when JiWei cannot take a record, otherwise its icon. */
    interface Probe<I> {
        fun resolvesRecord(): Boolean
        fun icon(): I?
    }

    fun <I> menuIcon(probe: Probe<I>): I? = if (probe.resolvesRecord()) probe.icon() else null

    class PackageProbe(private val pm: PackageManager) : Probe<Drawable> {
        override fun resolvesRecord(): Boolean =
            runCatching { pm.resolveActivity(Intent(ACTION_RECORD).setPackage(PACKAGE), 0) != null }.getOrDefault(false)

        override fun icon(): Drawable? = try {
            pm.getApplicationIcon(PACKAGE)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    /** Starts the record sheet; false when JiWei went away or refused, which is logged and otherwise silent. */
    fun launch(context: Context, song: Song, start: (Intent) -> Unit): Boolean {
        val intent = intent(listenRecord(song, context.packageName))
        return try {
            start(intent)
            true
        } catch (e: ActivityNotFoundException) {
            DiagLog.w("EchoJiWei", "record not handled", e)
            false
        } catch (e: SecurityException) {
            DiagLog.w("EchoJiWei", "record refused", e)
            false
        }
    }
}
