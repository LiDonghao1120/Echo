package com.novcloud.echo.playback

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.SimpleBasePlayer.MediaItemData
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
class SwitchingPlayerTest {
    private class Fake(ids: List<String>, index: Int) : SimpleBasePlayer(Looper.getMainLooper()) {
        var current: State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(ids.map { MediaItemData.Builder(it).setMediaItem(MediaItem.Builder().setMediaId(it).build()).build() })
            .setCurrentMediaItemIndex(index)
            .setPlaybackState(Player.STATE_READY)
            .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .build()

        override fun getState(): State = current

        fun change(build: (State.Builder) -> State.Builder) {
            current = build(current.buildUpon()).build()
            invalidateState()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            current = current.buildUpon().setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST).build()
            return Futures.immediateVoidFuture()
        }
    }

    private class Heard : Player.Listener {
        val transitions = ArrayList<Pair<String?, Int>>()
        val eventPlayers = ArrayList<Player>()
        var volumes = 0

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            transitions += mediaItem?.mediaId to reason
        }

        override fun onEvents(player: Player, events: Player.Events) {
            eventPlayers += player
        }

        override fun onVolumeChanged(volume: Float) {
            volumes++
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun switchingIsHeardAsAnAutomaticTransition() {
        val a = Fake(listOf("1", "2", "3"), 0)
        val b = Fake(listOf("1", "2", "3"), 1)
        val facade = SwitchingPlayer(a)
        val heard = Heard()
        facade.addListener(heard)
        facade.switchTo(b)
        idle()
        assertEquals(listOf<Pair<String?, Int>>("2" to Player.MEDIA_ITEM_TRANSITION_REASON_AUTO), heard.transitions)
        assertEquals("2", facade.currentMediaItem?.mediaId)
        assertEquals(1, facade.currentMediaItemIndex)
        assertTrue(heard.eventPlayers.isNotEmpty())
        heard.eventPlayers.forEach { assertSame(facade, it) }
    }

    @Test fun onlyTheCurrentPlayerIsHeard() {
        val a = Fake(listOf("1", "2"), 0)
        val b = Fake(listOf("1", "2"), 1)
        val facade = SwitchingPlayer(a)
        val heard = Heard()
        facade.addListener(heard)
        facade.switchTo(b)
        idle()
        heard.transitions.clear()
        heard.eventPlayers.clear()

        a.change { it.setPlaylist(listOf(MediaItemData.Builder("1").setMediaItem(MediaItem.Builder().setMediaId("1").build()).build())).setCurrentMediaItemIndex(0) }
        idle()
        assertTrue(heard.transitions.isEmpty())
        assertTrue(heard.eventPlayers.isEmpty())

        b.change { it.setCurrentMediaItemIndex(0) }
        idle()
        assertEquals("1", heard.transitions.single().first)
        heard.eventPlayers.forEach { assertSame(facade, it) }
    }

    @Test fun commandsGoToTheCurrentPlayerAndVolumeIsNotRelayed() {
        val a = Fake(listOf("1", "2"), 0)
        val b = Fake(listOf("1", "2"), 1)
        val facade = SwitchingPlayer(a)
        val heard = Heard()
        facade.addListener(heard)
        facade.switchTo(b)
        facade.pause()
        idle()
        assertEquals(false, b.playWhenReady)
        assertEquals(true, a.playWhenReady)
        b.change { it.setVolume(0.3f) }
        idle()
        assertEquals(0, heard.volumes)
    }

    @Test fun positionAndDurationMoveToTheIncomingSongTogether() {
        fun timed(index: Int, positionMs: Long) = Fake(listOf("1", "2"), index).apply {
            change {
                it.setPlaylist(
                    listOf("1" to 240_000_000L, "2" to 180_000_000L).map { (id, us) ->
                        MediaItemData.Builder(id).setMediaItem(MediaItem.Builder().setMediaId(id).build()).setDurationUs(us).build()
                    },
                ).setCurrentMediaItemIndex(index).setContentPositionMs(positionMs)
            }
        }
        val a = timed(0, 237_000)
        val b = timed(1, 1_200)
        idle()
        val facade = SwitchingPlayer(a)
        assertEquals(240_000, facade.duration)
        val seen = ArrayList<String>()
        facade.addListener(object : Player.Listener {
            fun note(at: String) {
                seen += "$at ${facade.currentMediaItem?.mediaId} ${facade.currentPosition} ${facade.duration}"
            }
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) = note("timeline")
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                assertEquals(237_000, oldPosition.positionMs)
                assertEquals("1", oldPosition.mediaItem?.mediaId)
                assertEquals(1_200, newPosition.positionMs)
                assertEquals("2", newPosition.mediaItem?.mediaId)
                note("discontinuity")
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = note("transition")
        })
        facade.switchTo(b)
        idle()
        assertEquals(3, seen.size)
        seen.forEach { line ->
            val (_, id, position, duration) = line.split(' ')
            assertEquals(line, "2", id)
            assertTrue(line, position.toLong() in 1_200L..2_000L)
            assertEquals(line, 180_000L, duration.toLong())
        }
    }
}
