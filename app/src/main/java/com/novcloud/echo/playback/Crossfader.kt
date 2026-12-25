package com.novcloud.echo.playback

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.novcloud.echo.diag.DiagLog
import com.novcloud.echo.playback.audio.AudioSettings
import com.novcloud.echo.playback.audio.EffectChain
import com.novcloud.echo.playback.audio.ReplayGainSink
import com.novcloud.echo.playback.audio.VolumeMix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** One ExoPlayer with its own audio session, ReplayGain sink and (once it is heard) effect chain. */
class Deck(val exo: ExoPlayer, val sink: ReplayGainSink?) {
    var effects: EffectChain? = null
    /** Effects follow the deck only once it is heard; a silent preload registers nothing. */
    var audible = false
}

/**
 * Crossfades between songs with two players. The current player owns the queue; when the rules say the next song
 * should crossfade, a second player prepares it, paused and silent, [CrossfadeRules.PREPARE_AHEAD_MS] before the end.
 * When the fade starts the second player is handed the whole queue around its item and becomes the current player
 * behind [player], so the session, notification, widget, lyrics and listening history see an ordinary automatic
 * transition at that moment. The old player keeps only its own song, plays the tail out under the fade and is then
 * released. Anything that goes wrong before the handoff leaves the old player's own (gapless) transition in place.
 */
class Crossfader(
    context: Context,
    private val scope: CoroutineScope,
    private val mix: VolumeMix,
    private val build: () -> Deck,
    private val settings: () -> AudioSettings,
    private val describe: (MediaItem) -> CrossfadeRules.Track?,
    private val sleepEndOfSong: () -> Boolean,
    private val heard: (Deck) -> Unit,
    private val released: (Deck) -> Unit,
) {
    var primary: Deck = build()
        private set

    /** The player the session and the service talk to. */
    val player: Facade = Facade(primary.exo)

    /** The current player: queue, shuffle order and the other ExoPlayer-only settings live here. */
    val exo: ExoPlayer get() = primary.exo

    val crossfading: Boolean get() = overlap != null

    /** Every live player, so audio settings reach all of them. */
    val decks: List<Deck> get() = listOfNotNull(primary, pending?.deck, overlap?.outgoing)

    private val focus = AudioFocus(context, pause = { player.pause() }, resume = { player.play() }, duck = { mix.duck = it })
    private val main = Handler(Looper.getMainLooper())
    private var pending: Pending? = null
    private var overlap: Overlap? = null
    private var abandoned: String? = null
    private var decided: String? = null
    private var reason = CrossfadeRules.Reason.Off
    private var loop: Job? = null

    private class Pending(val deck: Deck, val key: String, val requestedAt: Long) {
        var readyAt = -1L
    }

    private class Overlap(val outgoing: Deck, val incoming: Deck, val lengthMs: Long, val startedAt: Long) {
        var progress = 0f
        var hurriedAt = -1L
        var hurriedFrom = 0f
        var job: Job? = null
    }

    init {
        watch(primary)
        primary.audible = true
        mix.gain(primary.exo, 1f)
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = focus.playing(playWhenReady)
        })
    }

    fun start() {
        heard(primary)
        loop?.cancel()
        loop = scope.launch {
            while (isActive) {
                val wait = DiagLog.guard("crossfade") { step() } ?: IDLE_MS
                delay(wait)
            }
        }
    }

    /** Checks the current pair of songs and moves the next one along: prepare, start the fade, or let go. Returns the wait until the next check. */
    private fun step(): Long {
        if (overlap != null) return IDLE_MS
        val s = settings()
        val p = primary.exo
        val fadeMs = s.crossfadeSeconds.coerceIn(CrossfadeRules.MIN_SECONDS, CrossfadeRules.MAX_SECONDS) * 1000L
        val index = p.currentMediaItemIndex
        val nextIndex = p.nextMediaItemIndex
        val current = p.currentMediaItem
        val next = if (nextIndex == C.INDEX_UNSET) null else p.getMediaItemAt(nextIndex)
        val key = "${current?.mediaId}@$index>${next?.mediaId}@$nextIndex"
        val duration = p.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        val decisionKey = "$key|${s.crossfade}|$fadeMs|${s.keepAlbumsGapless}|${p.repeatMode}|${sleepEndOfSong()}|${duration != null}"
        if (decisionKey != decided) {
            decided = decisionKey
            val here = current?.let(describe)?.let { t -> if (duration != null) t.copy(durationMs = duration) else t }
            reason = CrossfadeRules.decide(
                s.crossfade, fadeMs, s.keepAlbumsGapless, here, next?.let(describe),
                repeatOne = p.repeatMode == Player.REPEAT_MODE_ONE || nextIndex == index && nextIndex != C.INDEX_UNSET,
                sleepEndOfSong = sleepEndOfSong(),
            )
            if (s.crossfade) DiagLog.i(TAG, "decision ${reason.name} for ${current?.mediaId} -> ${next?.mediaId} (fade $fadeMs ms)")
        }
        if (!reason.crossfade || next == null || duration == null) {
            dropPending("decision ${reason.name}")
            return IDLE_MS
        }
        pending?.takeIf { it.key != key }?.let { dropPending("next song changed") }
        if (abandoned != null && abandoned != key) abandoned = null
        if (key == abandoned) return IDLE_MS
        if (p.playbackState != Player.STATE_READY || !p.playWhenReady) return IDLE_MS
        val remaining = duration - p.currentPosition
        if (remaining > CrossfadeRules.PREPARE_AHEAD_MS) return (remaining - CrossfadeRules.PREPARE_AHEAD_MS).coerceIn(MIN_WAIT_MS, IDLE_MS)
        val pd = pending ?: prepare(next, key, remaining)
        if (remaining > fadeMs) return ((remaining - fadeMs) / 2).coerceIn(MIN_WAIT_MS, IDLE_MS)
        if (pd.deck.exo.playbackState == Player.STATE_READY) {
            handOff(pd, CrossfadeRules.fadeLength(fadeMs, remaining))
            return IDLE_MS
        }
        if (remaining < LAST_CHANCE_MS) {
            abandoned = key
            dropPending("next song not ready ${now() - pd.requestedAt} ms after preparing")
            return IDLE_MS
        }
        return MIN_WAIT_MS
    }

    private fun prepare(next: MediaItem, key: String, remaining: Long): Pending {
        val deck = build()
        watch(deck)
        mix.gain(deck.exo, 0f)
        deck.exo.setMediaItem(next)
        deck.exo.playWhenReady = false
        deck.exo.prepare()
        DiagLog.i(TAG, "preparing ${next.mediaId} with $remaining ms left")
        return Pending(deck, key, now()).also { pending = it }
    }

    private fun handOff(pd: Pending, lengthMs: Long) {
        val old = primary
        val oldExo = old.exo
        val newExo = pd.deck.exo
        val n = oldExo.mediaItemCount
        val nextIndex = oldExo.nextMediaItemIndex
        if (nextIndex == C.INDEX_UNSET || newExo.currentMediaItem?.mediaId != oldExo.getMediaItemAt(nextIndex).mediaId) {
            abandoned = pd.key
            dropPending("queue changed at the handoff")
            return
        }
        pending = null
        val items = (0 until n).map(oldExo::getMediaItemAt)
        if (nextIndex > 0) newExo.addMediaItems(0, items.subList(0, nextIndex).toList())
        if (nextIndex + 1 < n) newExo.addMediaItems(items.subList(nextIndex + 1, n).toList())
        newExo.shuffleModeEnabled = oldExo.shuffleModeEnabled
        oldExo.shuffleOrder.takeIf { it.length == newExo.mediaItemCount }?.let(newExo::setShuffleOrder)
        newExo.repeatMode = oldExo.repeatMode
        newExo.pauseAtEndOfMediaItems = oldExo.pauseAtEndOfMediaItems
        newExo.playbackParameters = oldExo.playbackParameters

        pd.deck.audible = true
        val attachStart = SystemClock.elapsedRealtimeNanos()
        heard(pd.deck)
        val attachMs = (SystemClock.elapsedRealtimeNanos() - attachStart) / 1_000_000.0
        mix.gain(newExo, 0f)
        newExo.play()
        primary = pd.deck
        val o = Overlap(old, pd.deck, lengthMs, now())
        overlap = o
        player.switchTo(newExo)

        oldExo.repeatMode = Player.REPEAT_MODE_OFF
        oldExo.shuffleModeEnabled = false
        oldExo.pauseAtEndOfMediaItems = false
        val at = oldExo.currentMediaItemIndex
        if (at + 1 < oldExo.mediaItemCount) oldExo.removeMediaItems(at + 1, oldExo.mediaItemCount)
        if (at > 0) oldExo.removeMediaItems(0, at)
        DiagLog.i(
            TAG,
            "handoff to ${newExo.currentMediaItem?.mediaId}: fade $lengthMs ms, prepared in ${if (pd.readyAt >= 0) pd.readyAt - pd.requestedAt else -1} ms, " +
                "outgoing at ${oldExo.currentPosition}/${oldExo.duration} ms, sessions ${oldExo.audioSessionId} -> ${newExo.audioSessionId}, " +
                if (newExo.audioSessionId == C.AUDIO_SESSION_ID_UNSET) "effects wait for the session" else "effects attached in ${"%.1f".format(java.util.Locale.ROOT, attachMs)} ms",
        )
        o.job = scope.launch {
            var logged = false
            var headroom = 1f
            var lowest = 1f
            while (isActive) {
                val p = CrossfadeRules.progress(now() - o.startedAt, o.lengthMs, o.hurriedAt, o.hurriedFrom)
                o.progress = p
                val a = CrossfadeRules.outgoingGain(p)
                val b = CrossfadeRules.incomingGain(p)
                val target = if (p >= 1f) 1f else CrossfadeRules.headroom(a, b, o.outgoing.sink?.peak ?: 1f, o.incoming.sink?.peak ?: 1f)
                headroom = CrossfadeRules.smoothHeadroom(headroom, target)
                lowest = minOf(lowest, headroom)
                mix.gain(o.outgoing.exo, a * headroom)
                mix.gain(o.incoming.exo, b * headroom)
                if (!logged && p >= 0.5f) {
                    logged = true
                    DiagLog.i(
                        TAG,
                        "mid-fade: outgoing ${o.outgoing.exo.currentPosition} ms peak ${"%.2f".format(java.util.Locale.ROOT, o.outgoing.sink?.peak ?: -1f)}, " +
                            "incoming ${o.incoming.exo.currentPosition} ms peak ${"%.2f".format(java.util.Locale.ROOT, o.incoming.sink?.peak ?: -1f)}, " +
                            "headroom ${"%.2f".format(java.util.Locale.ROOT, headroom)}",
                    )
                }
                if (p >= 1f && headroom >= 1f) break
                delay(RAMP_STEP_MS)
            }
            if (lowest < 1f) DiagLog.i(TAG, "overlap limited to ${"%.2f".format(java.util.Locale.ROOT, lowest)} at the loudest")
            finish(o, "complete")
        }
    }

    /** Next pressed during the fade: the incoming song is already playing, so only the rest of the fade is shortened. */
    private fun hurry(): Boolean {
        val o = overlap ?: return false
        if (o.hurriedAt < 0) {
            o.hurriedFrom = o.progress
            o.hurriedAt = now() - o.startedAt
            DiagLog.i(TAG, "next during the fade at ${(o.progress * 100).toInt()}%: finishing over ${CrossfadeRules.HURRY_MS} ms")
        }
        return true
    }

    /** Ends a fade in progress at once, leaving only the incoming song. */
    fun endFade(why: String) = cut(why)

    private fun cut(why: String) {
        overlap?.let { finish(it, "cancelled by $why") }
    }

    private fun finish(o: Overlap, why: String) {
        if (overlap !== o) return
        overlap = null
        o.job?.cancel()
        mix.gain(o.incoming.exo, 1f)
        DiagLog.i(TAG, "fade $why after ${now() - o.startedAt} ms (incoming at ${o.incoming.exo.currentPosition} ms)")
        release(o.outgoing)
    }

    private fun dropPending(why: String) {
        val pd = pending ?: return
        pending = null
        DiagLog.i(TAG, "dropped prepared ${pd.deck.exo.currentMediaItem?.mediaId}: $why")
        release(pd.deck)
    }

    private fun release(deck: Deck) {
        mix.remove(deck.exo)
        released(deck)
        deck.exo.release()
    }

    private fun watch(deck: Deck) {
        deck.exo.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (!deck.audible) return
                val start = SystemClock.elapsedRealtimeNanos()
                heard(deck)
                val o = overlap
                if (o?.incoming === deck) {
                    val ms = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
                    DiagLog.i(TAG, "incoming session $audioSessionId: effects attached in ${"%.1f".format(java.util.Locale.ROOT, ms)} ms, ${now() - o.startedAt} ms into the fade")
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val pd = pending
                if (pd?.deck === deck && playbackState == Player.STATE_READY && pd.readyAt < 0) {
                    pd.readyAt = now()
                    DiagLog.i(TAG, "prepared ${deck.exo.currentMediaItem?.mediaId} in ${pd.readyAt - pd.requestedAt} ms")
                }
                val o = overlap
                if (o?.outgoing === deck && (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE)) {
                    main.post { finish(o, "ended with the outgoing song") }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val pd = pending
                val o = overlap
                when {
                    pd?.deck === deck -> main.post {
                        if (pending === pd) {
                            abandoned = pd.key
                            dropPending("preparation failed: ${error.errorCodeName}")
                        }
                    }
                    o?.outgoing === deck -> main.post { finish(o, "by an outgoing error ${error.errorCodeName}") }
                }
            }
        })
    }

    private fun now() = SystemClock.elapsedRealtime()

    inner class Facade(initial: Player) : SwitchingPlayer(initial) {
        override fun play() {
            if (!focus.request()) return
            super.play()
        }

        override fun setPlayWhenReady(p0: Boolean) = if (p0) play() else pause()

        override fun pause() {
            cut("pause")
            super.pause()
        }

        override fun stop() {
            cut("stop")
            dropPending("stop")
            super.stop()
            focus.abandon()
        }

        override fun seekTo(p0: Long) {
            cut("seek")
            super.seekTo(p0)
        }

        override fun seekTo(p0: Int, p1: Long) {
            cut("seek")
            super.seekTo(p0, p1)
        }

        override fun seekToDefaultPosition() {
            cut("seek")
            super.seekToDefaultPosition()
        }

        override fun seekToDefaultPosition(p0: Int) {
            cut("seek")
            super.seekToDefaultPosition(p0)
        }

        override fun seekBack() {
            cut("seek")
            super.seekBack()
        }

        override fun seekForward() {
            cut("seek")
            super.seekForward()
        }

        override fun seekToPrevious() {
            cut("previous")
            super.seekToPrevious()
        }

        override fun seekToPreviousMediaItem() {
            cut("previous")
            super.seekToPreviousMediaItem()
        }

        override fun seekToNext() {
            if (!hurry()) super.seekToNext()
        }

        override fun seekToNextMediaItem() {
            if (!hurry()) super.seekToNextMediaItem()
        }

        override fun setMediaItems(p0: List<MediaItem>) {
            cut("new queue")
            super.setMediaItems(p0)
        }

        override fun setMediaItems(p0: List<MediaItem>, p1: Boolean) {
            cut("new queue")
            super.setMediaItems(p0, p1)
        }

        override fun setMediaItems(p0: List<MediaItem>, p1: Int, p2: Long) {
            cut("new queue")
            super.setMediaItems(p0, p1, p2)
        }

        override fun setMediaItem(p0: MediaItem) {
            cut("new queue")
            super.setMediaItem(p0)
        }

        override fun setMediaItem(p0: MediaItem, p1: Long) {
            cut("new queue")
            super.setMediaItem(p0, p1)
        }

        override fun setMediaItem(p0: MediaItem, p1: Boolean) {
            cut("new queue")
            super.setMediaItem(p0, p1)
        }

        override fun clearMediaItems() {
            cut("cleared queue")
            super.clearMediaItems()
        }

        override fun setVolume(p0: Float) {
            mix.user = p0
        }

        override fun getVolume(): Float = mix.user

        override fun release() {
            loop?.cancel()
            overlap?.let { finish(it, "cancelled by release") }
            dropPending("release")
            focus.release()
            mix.remove(primary.exo)
            released(primary)
            super.release()
        }
    }

    private companion object {
        const val TAG = "EchoFade"
        const val IDLE_MS = 500L
        const val MIN_WAIT_MS = 20L
        const val RAMP_STEP_MS = CrossfadeRules.RAMP_STEP_MS
        /** Later than this before the end, a fade that has not started gives way to the ordinary transition. */
        const val LAST_CHANCE_MS = 250L
    }
}
