package com.novcloud.echo.playback

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh

/**
 * When one song should crossfade into the next, kept free of the player.
 *
 * Consecutive tracks of one album keep the player's own gapless transition (a live record or a mixed album runs
 * on), everything else that ends on its own overlaps the next song by the fade length.
 */
object CrossfadeRules {
    const val MIN_SECONDS = 1
    const val MAX_SECONDS = 12
    const val DEFAULT_SECONDS = 5

    /** Both songs have to be at least this many fade lengths long. */
    const val MIN_LENGTH_IN_FADES = 3

    /** The next song is prepared this long before the current one ends. */
    const val PREPARE_AHEAD_MS = 15_000L

    /** Pressing next during a fade finishes the rest of it over this long. */
    const val HURRY_MS = 300L

    /**
     * What the rules need to know about a song. [albumKey] is null for an unknown album; [track] 0 is a missing
     * track number; [lastOnDisc] says whether no later track of the same disc is in the library.
     */
    data class Track(
        val albumKey: String?,
        val disc: Int,
        val track: Int,
        val lastOnDisc: Boolean,
        val durationMs: Long,
    )

    enum class Reason(val crossfade: Boolean) {
        Off(false),
        NoNext(false),
        RepeatOne(false),
        SleepEndOfSong(false),
        ShortTrack(false),
        SameAlbum(false),
        Crossfade(true),
    }

    fun decide(
        enabled: Boolean,
        fadeMs: Long,
        keepAlbumsGapless: Boolean,
        current: Track?,
        next: Track?,
        repeatOne: Boolean,
        sleepEndOfSong: Boolean,
    ): Reason = when {
        !enabled || fadeMs <= 0 -> Reason.Off
        repeatOne -> Reason.RepeatOne
        current == null || next == null -> Reason.NoNext
        sleepEndOfSong -> Reason.SleepEndOfSong
        current.durationMs < fadeMs * MIN_LENGTH_IN_FADES || next.durationMs < fadeMs * MIN_LENGTH_IN_FADES -> Reason.ShortTrack
        keepAlbumsGapless && runsOn(current, next) -> Reason.SameAlbum
        else -> Reason.Crossfade
    }

    /** [next] continues [current] on the same album: the following track, or track 1 of the next disc. */
    fun runsOn(current: Track, next: Track): Boolean {
        val album = current.albumKey ?: return false
        if (album != next.albumKey) return false
        if (current.track <= 0 || next.track <= 0) return true
        val disc = current.disc.coerceAtLeast(1)
        val nextDisc = next.disc.coerceAtLeast(1)
        return nextDisc == disc && next.track == current.track + 1 ||
            nextDisc == disc + 1 && next.track == 1 && current.lastOnDisc
    }

    /** The fade that starts with [remainingMs] of the outgoing song left. */
    fun fadeLength(fadeMs: Long, remainingMs: Long): Long = minOf(fadeMs, remainingMs).coerceAtLeast(0)

    /** Equal-power gains at [progress] 0..1: the outgoing song's, then the incoming song's. */
    fun outgoingGain(progress: Float): Float = cos(progress.coerceIn(0f, 1f) * (PI / 2).toFloat()).coerceIn(0f, 1f)

    fun incomingGain(progress: Float): Float = sin(progress.coerceIn(0f, 1f) * (PI / 2).toFloat()).coerceIn(0f, 1f)

    /** Below this the summed peaks of the two songs are left alone; above it they are bent softly towards full scale. */
    const val LIMIT_KNEE = 0.9f

    /** How far the overlap's headroom may recover per [RAMP_STEP_MS], so loud passages do not pump. */
    const val HEADROOM_RECOVERY = 0.02f

    const val RAMP_STEP_MS = 20L

    /**
     * The factor both players' gains are multiplied by during an overlap so the two songs together stay under full scale.
     *
     * The songs play on separate AudioTracks that the system mixes, so there is no point where the summed samples can be
     * limited. Each player meters its own output instead ([outPeak], [inPeak]: recent peak, 0..1+, after ReplayGain), and the
     * worst case of the mix is the gains times those peaks added up. Under [LIMIT_KNEE] (or under what the louder song reaches
     * alone, which is how it always plays) nothing changes; above it a tanh knee keeps the sum below 1. Quiet pairs therefore
     * keep the full equal-power curve, and only two loud songs are turned down, and only while both are heard.
     */
    fun headroom(outGain: Float, inGain: Float, outPeak: Float, inPeak: Float): Float {
        val a = outGain * outPeak.coerceAtLeast(0f)
        val b = inGain * inPeak.coerceAtLeast(0f)
        val sum = a + b
        val threshold = maxOf(LIMIT_KNEE, minOf(1f, maxOf(a, b)))
        if (sum <= threshold || sum <= 0f) return 1f
        val room = 1f - threshold
        val limited = if (room <= 0f) 1f else threshold + room * tanh((sum - threshold) / room)
        return (limited / sum).coerceIn(0f, 1f)
    }

    /** Headroom follows a drop at once and recovers by at most [HEADROOM_RECOVERY] per step. */
    fun smoothHeadroom(previous: Float, target: Float): Float =
        if (target <= previous) target else minOf(target, previous + HEADROOM_RECOVERY)

    /**
     * Fade progress [elapsedMs] into a fade of [lengthMs]; after a hurry at [hurriedAtMs] (with the progress it had
     * reached then) the rest runs over [HURRY_MS].
     */
    fun progress(elapsedMs: Long, lengthMs: Long, hurriedAtMs: Long = -1, hurriedFrom: Float = 0f): Float {
        if (hurriedAtMs >= 0) {
            val t = ((elapsedMs - hurriedAtMs).toFloat() / HURRY_MS).coerceIn(0f, 1f)
            return (hurriedFrom + (1f - hurriedFrom) * t).coerceIn(0f, 1f)
        }
        if (lengthMs <= 0) return 1f
        return (elapsedMs.toFloat() / lengthMs).coerceIn(0f, 1f)
    }
}
