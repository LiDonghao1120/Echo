package com.novcloud.echo.playback

import com.novcloud.echo.playback.CrossfadeRules.Reason
import com.novcloud.echo.playback.CrossfadeRules.Track
import com.novcloud.echo.playback.audio.AudioSettings
import com.novcloud.echo.playback.audio.VolumeMix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CrossfadeTest {
    private val fade = 5_000L

    private fun t(album: String?, track: Int, disc: Int = 1, last: Boolean = false, ms: Long = 240_000) = Track(album, disc, track, last, ms)

    private fun decide(
        current: Track?,
        next: Track?,
        enabled: Boolean = true,
        gapless: Boolean = true,
        repeatOne: Boolean = false,
        sleep: Boolean = false,
        fadeMs: Long = fade,
    ) = CrossfadeRules.decide(enabled, fadeMs, gapless, current, next, repeatOne, sleep)

    @Test fun offKeepsTheOrdinaryTransition() {
        assertEquals(Reason.Off, decide(t("a", 1), t("b", 1), enabled = false))
        assertFalse(Reason.Off.crossfade)
    }

    @Test fun nothingToFadeInto() {
        assertEquals(Reason.NoNext, decide(t("a", 1), null))
        assertEquals(Reason.RepeatOne, decide(t("a", 1), t("a", 1), repeatOne = true))
        assertEquals(Reason.SleepEndOfSong, decide(t("a", 1), t("b", 1), sleep = true))
    }

    @Test fun eitherSongShorterThanThreeFadesIsNotFaded() {
        assertEquals(Reason.ShortTrack, decide(t("a", 1, ms = 14_999), t("b", 1)))
        assertEquals(Reason.ShortTrack, decide(t("a", 1), t("b", 1, ms = 14_000)))
        assertEquals(Reason.Crossfade, decide(t("a", 1, ms = 15_000), t("b", 1, ms = 15_000)))
        assertEquals(Reason.ShortTrack, decide(t("a", 1, ms = 30_000), t("b", 1), fadeMs = 12_000))
    }

    @Test fun consecutiveAlbumTracksStayGapless() {
        assertEquals(Reason.SameAlbum, decide(t("a", 3), t("a", 4)))
        assertEquals(Reason.Crossfade, decide(t("a", 3), t("a", 4), gapless = false))
        assertEquals(Reason.Crossfade, decide(t("a", 3), t("a", 5)))
        assertEquals(Reason.Crossfade, decide(t("a", 4), t("a", 3)))
        assertEquals(Reason.Crossfade, decide(t("a", 3), t("b", 4)))
    }

    @Test fun nextDiscCountsOnlyFromItsLastTrack() {
        assertEquals(Reason.SameAlbum, decide(t("a", 12, disc = 1, last = true), t("a", 1, disc = 2)))
        assertEquals(Reason.Crossfade, decide(t("a", 7, disc = 1, last = false), t("a", 1, disc = 2)))
        assertEquals(Reason.Crossfade, decide(t("a", 12, disc = 1, last = true), t("a", 2, disc = 2)))
        assertEquals(Reason.Crossfade, decide(t("a", 12, disc = 1, last = true), t("a", 1, disc = 3)))
        assertEquals(Reason.SameAlbum, decide(t("a", 2, disc = 0), t("a", 3, disc = 1)))
    }

    @Test fun missingTrackNumbersNeedOnlyTheSameAlbum() {
        assertEquals(Reason.SameAlbum, decide(t("a", 0), t("a", 0)))
        assertEquals(Reason.SameAlbum, decide(t("a", 5), t("a", 0)))
        assertEquals(Reason.Crossfade, decide(t("a", 0), t("b", 0)))
    }

    @Test fun unknownAlbumsAreNeverOneAlbum() {
        assertEquals(Reason.Crossfade, decide(t(null, 1), t(null, 2)))
        assertEquals(Reason.Crossfade, decide(t(null, 0), t(null, 0)))
    }

    @Test fun fadeIsCutToWhatIsLeft() {
        assertEquals(5_000L, CrossfadeRules.fadeLength(5_000, 5_000))
        assertEquals(3_200L, CrossfadeRules.fadeLength(5_000, 3_200))
        assertEquals(0L, CrossfadeRules.fadeLength(5_000, -40))
    }

    @Test fun equalPowerGainsKeepLoudnessConstant() {
        assertEquals(1f, CrossfadeRules.outgoingGain(0f), 1e-6f)
        assertEquals(0f, CrossfadeRules.incomingGain(0f), 1e-6f)
        assertEquals(0f, CrossfadeRules.outgoingGain(1f), 1e-6f)
        assertEquals(1f, CrossfadeRules.incomingGain(1f), 1e-6f)
        for (i in 0..100) {
            val p = i / 100f
            val a = CrossfadeRules.outgoingGain(p)
            val b = CrossfadeRules.incomingGain(p)
            assertEquals(1f, a * a + b * b, 1e-5f)
            if (i > 0) {
                assertTrue(a <= CrossfadeRules.outgoingGain((i - 1) / 100f))
                assertTrue(b >= CrossfadeRules.incomingGain((i - 1) / 100f))
            }
        }
        assertEquals(CrossfadeRules.outgoingGain(0.5f), CrossfadeRules.incomingGain(0.5f), 1e-6f)
        assertEquals(1f, CrossfadeRules.outgoingGain(-2f), 0f)
        assertEquals(1f, CrossfadeRules.incomingGain(3f), 0f)
    }

    @Test fun progressRunsOverTheFadeAndAHurryFinishesInThreeHundredMs() {
        assertEquals(0f, CrossfadeRules.progress(0, 5_000), 0f)
        assertEquals(0.5f, CrossfadeRules.progress(2_500, 5_000), 1e-6f)
        assertEquals(1f, CrossfadeRules.progress(9_000, 5_000), 0f)
        assertEquals(1f, CrossfadeRules.progress(0, 0), 0f)
        val from = CrossfadeRules.progress(1_000, 5_000)
        assertEquals(0.2f, from, 1e-6f)
        assertEquals(0.2f, CrossfadeRules.progress(1_000, 5_000, hurriedAtMs = 1_000, hurriedFrom = from), 1e-6f)
        assertEquals(0.6f, CrossfadeRules.progress(1_150, 5_000, hurriedAtMs = 1_000, hurriedFrom = from), 1e-6f)
        assertEquals(1f, CrossfadeRules.progress(1_000 + CrossfadeRules.HURRY_MS, 5_000, hurriedAtMs = 1_000, hurriedFrom = from), 0f)
    }

    @Test fun volumeIsTheProductOfItsOwners() {
        assertEquals(0.5f * 0.8f * 0.2f * 0.9f * 0.7f, VolumeMix.level(0.5f, 0.8f, 0.2f, 0.9f, 0.7f), 1e-6f)
        assertEquals(1f, VolumeMix.level(1f, 1f, 1f, 1f, 1f), 0f)
        assertEquals(0f, VolumeMix.level(1f, 0f, 1f, 1f, 1f), 0f)
        val out = CrossfadeRules.outgoingGain(0.3f)
        assertTrue(abs(VolumeMix.level(0.5f, 1f, 1f, 1f, out) - 0.5f * out) < 1e-6f)
    }

    @Test fun settingsKeepCrossfadeChoices() {
        val d = AudioSettings()
        assertFalse(d.crossfade)
        assertEquals(5, d.crossfadeSeconds)
        assertTrue(d.keepAlbumsGapless)
        val s = AudioSettings(crossfade = true, crossfadeSeconds = 9, keepAlbumsGapless = false, fade = false)
        assertEquals(s, AudioSettings.fromJson(s.toJson()))
        val old = """{"eq":true,"preset":"rock","rg":"Track","fade":true}"""
        val upgraded = AudioSettings.fromJson(old)
        assertFalse(upgraded.crossfade)
        assertEquals(CrossfadeRules.DEFAULT_SECONDS, upgraded.crossfadeSeconds)
        assertTrue(upgraded.keepAlbumsGapless)
        assertEquals(CrossfadeRules.MAX_SECONDS, AudioSettings.fromJson("""{"xf":true,"xfSec":40}""").crossfadeSeconds)
        assertEquals(CrossfadeRules.MIN_SECONDS, AudioSettings.fromJson("""{"xf":true,"xfSec":0}""").crossfadeSeconds)
    }

    @Test fun twoLoudSongsAreKeptUnderFullScaleThroughTheWholeOverlap() {
        var lowest = 1f
        for (i in 0..100) {
            val p = i / 100f
            val a = CrossfadeRules.outgoingGain(p)
            val b = CrossfadeRules.incomingGain(p)
            val h = CrossfadeRules.headroom(a, b, 1f, 1f)
            assertTrue("sum at $p", (a + b) * h <= 1f + 1e-5f)
            assertTrue(h in 0f..1f)
            lowest = minOf(lowest, h)
        }
        assertEquals(1f, CrossfadeRules.headroom(1f, 0f, 1f, 1f), 0f)
        assertEquals(1f, CrossfadeRules.headroom(0f, 1f, 1f, 1f), 0f)
        assertTrue(lowest < 0.75f)
    }

    @Test fun quietPairsKeepTheEqualPowerCurve() {
        for (i in 0..100) {
            val p = i / 100f
            assertEquals(1f, CrossfadeRules.headroom(CrossfadeRules.outgoingGain(p), CrossfadeRules.incomingGain(p), 0.5f, 0.6f), 0f)
        }
    }

    @Test fun theKneeIsSoftAndOnlyBendsAboveIt() {
        assertEquals(1f, CrossfadeRules.headroom(0.5f, 0.4f, 1f, 1f), 0f)
        val justOver = CrossfadeRules.headroom(0.5f, 0.45f, 1f, 1f)
        assertTrue(justOver < 1f && justOver > 0.97f)
        var last = Float.MAX_VALUE
        for (k in 0..30) {
            val sum = 0.9f + k * 0.03f
            val h = CrossfadeRules.headroom(sum / 2, sum / 2, 1f, 1f)
            val out = sum * h
            assertTrue(out <= 1f)
            assertTrue(h <= last)
            last = h
        }
        assertEquals(1f, CrossfadeRules.headroom(0f, 0f, 0f, 0f), 0f)
    }

    @Test fun headroomDropsAtOnceAndRecoversSlowly() {
        assertEquals(0.6f, CrossfadeRules.smoothHeadroom(1f, 0.6f), 0f)
        assertEquals(0.62f, CrossfadeRules.smoothHeadroom(0.6f, 1f), 1e-6f)
        assertEquals(0.61f, CrossfadeRules.smoothHeadroom(0.6f, 0.61f), 1e-6f)
        var h = 0.5f
        var steps = 0
        while (h < 1f) { h = CrossfadeRules.smoothHeadroom(h, 1f); steps++ }
        assertTrue(steps in 25..26)
    }

    @Test fun thePeakMeterRisesAtOnceAndFallsOverItsRelease() {
        assertEquals(0.8f, com.novcloud.echo.playback.audio.PeakMeter.next(0.1f, 0.8f, 441, 44_100), 0f)
        val afterRelease = com.novcloud.echo.playback.audio.PeakMeter.next(1f, 0f, (44_100 * com.novcloud.echo.playback.audio.PeakMeter.PEAK_RELEASE_S).toInt(), 44_100)
        assertEquals(kotlin.math.exp(-1.0).toFloat(), afterRelease, 1e-3f)
        assertEquals(0.5f, com.novcloud.echo.playback.audio.PeakMeter.next(0.5f, 0.2f, 0, 44_100), 0f)
    }
}
