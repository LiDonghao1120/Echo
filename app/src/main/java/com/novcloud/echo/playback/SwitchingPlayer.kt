package com.novcloud.echo.playback

import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.FlagSet
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Size
import java.util.concurrent.CopyOnWriteArraySet

/**
 * A player whose work is done by [player], which can be replaced while listeners stay registered: the media session,
 * the service and the fade layers keep talking to this one object. After [switchTo] the listeners hear the change as
 * an automatic transition to the new player's current item, as they would at a gapless boundary. Volume changes are
 * not passed on: per-player volume is the mixer's business, not the session's.
 */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
open class SwitchingPlayer(initial: Player) : Player {
    var player: Player = initial
        private set

    private val listeners = CopyOnWriteArraySet<Player.Listener>()
    private val relay = Relay()

    init {
        initial.addListener(relay)
    }

    override fun addListener(p0: Player.Listener) {
        listeners.add(p0)
    }

    override fun removeListener(p0: Player.Listener) {
        listeners.remove(p0)
    }

    /** Hands the work to [next], which already holds the queue and is at the item that follows. */
    fun switchTo(next: Player) {
        val old = player
        if (next === old) return
        val oldPosition = positionInfo(old)
        val oldCommands = old.availableCommands
        val oldState = old.playbackState
        val oldPlayWhenReady = old.playWhenReady
        val oldPlaying = old.isPlaying
        val oldLoading = old.isLoading
        old.removeListener(relay)
        player = next
        next.addListener(relay)

        val events = FlagSet.Builder()
        fun fire(event: Int, call: (Player.Listener) -> Unit) {
            events.add(event)
            listeners.forEach(call)
        }
        val item = next.currentMediaItem
        val timeline = next.currentTimeline
        fire(Player.EVENT_TIMELINE_CHANGED) { it.onTimelineChanged(timeline, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE) }
        val newPosition = positionInfo(next)
        fire(Player.EVENT_POSITION_DISCONTINUITY) { it.onPositionDiscontinuity(oldPosition, newPosition, Player.DISCONTINUITY_REASON_AUTO_TRANSITION) }
        fire(Player.EVENT_MEDIA_ITEM_TRANSITION) { it.onMediaItemTransition(item, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) }
        val tracks = next.currentTracks
        fire(Player.EVENT_TRACKS_CHANGED) { it.onTracksChanged(tracks) }
        val metadata = next.mediaMetadata
        fire(Player.EVENT_MEDIA_METADATA_CHANGED) { it.onMediaMetadataChanged(metadata) }
        if (next.isLoading != oldLoading) fire(Player.EVENT_IS_LOADING_CHANGED) { it.onIsLoadingChanged(next.isLoading) }
        if (next.playbackState != oldState) fire(Player.EVENT_PLAYBACK_STATE_CHANGED) { it.onPlaybackStateChanged(next.playbackState) }
        if (next.playWhenReady != oldPlayWhenReady) {
            fire(Player.EVENT_PLAY_WHEN_READY_CHANGED) { it.onPlayWhenReadyChanged(next.playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
        }
        if (next.isPlaying != oldPlaying) fire(Player.EVENT_IS_PLAYING_CHANGED) { it.onIsPlayingChanged(next.isPlaying) }
        if (next.availableCommands != oldCommands) fire(Player.EVENT_AVAILABLE_COMMANDS_CHANGED) { it.onAvailableCommandsChanged(next.availableCommands) }
        val all = Player.Events(events.build())
        listeners.forEach { it.onEvents(this, all) }
    }

    private fun positionInfo(p: Player): Player.PositionInfo {
        val index = p.currentMediaItemIndex
        val timeline = p.currentTimeline
        val window = if (timeline.isEmpty || index >= timeline.windowCount) null else timeline.getWindow(index, Timeline.Window())
        val periodIndex = p.currentPeriodIndex
        val periodUid = if (timeline.isEmpty || periodIndex >= timeline.periodCount) null else timeline.getUidOfPeriod(periodIndex)
        return Player.PositionInfo(
            window?.uid, index, p.currentMediaItem, periodUid, periodIndex,
            p.currentPosition, p.contentPosition, C.INDEX_UNSET, C.INDEX_UNSET,
        )
    }

    override fun getApplicationLooper(): Looper = player.getApplicationLooper()
    override fun setMediaItems(p0: List<MediaItem>) = player.setMediaItems(p0)
    override fun setMediaItems(p0: List<MediaItem>, p1: Boolean) = player.setMediaItems(p0, p1)
    override fun setMediaItems(p0: List<MediaItem>, p1: Int, p2: Long) = player.setMediaItems(p0, p1, p2)
    override fun setMediaItem(p0: MediaItem) = player.setMediaItem(p0)
    override fun setMediaItem(p0: MediaItem, p1: Long) = player.setMediaItem(p0, p1)
    override fun setMediaItem(p0: MediaItem, p1: Boolean) = player.setMediaItem(p0, p1)
    override fun addMediaItem(p0: MediaItem) = player.addMediaItem(p0)
    override fun addMediaItem(p0: Int, p1: MediaItem) = player.addMediaItem(p0, p1)
    override fun addMediaItems(p0: List<MediaItem>) = player.addMediaItems(p0)
    override fun addMediaItems(p0: Int, p1: List<MediaItem>) = player.addMediaItems(p0, p1)
    override fun moveMediaItem(p0: Int, p1: Int) = player.moveMediaItem(p0, p1)
    override fun moveMediaItems(p0: Int, p1: Int, p2: Int) = player.moveMediaItems(p0, p1, p2)
    override fun replaceMediaItem(p0: Int, p1: MediaItem) = player.replaceMediaItem(p0, p1)
    override fun replaceMediaItems(p0: Int, p1: Int, p2: List<MediaItem>) = player.replaceMediaItems(p0, p1, p2)
    override fun removeMediaItem(p0: Int) = player.removeMediaItem(p0)
    override fun removeMediaItems(p0: Int, p1: Int) = player.removeMediaItems(p0, p1)
    override fun clearMediaItems() = player.clearMediaItems()
    override fun isCommandAvailable(p0: Int): Boolean = player.isCommandAvailable(p0)
    override fun canAdvertiseSession(): Boolean = player.canAdvertiseSession()
    override fun getAvailableCommands(): Player.Commands = player.getAvailableCommands()
    override fun prepare() = player.prepare()
    override fun getPlaybackState(): Int = player.getPlaybackState()
    override fun getPlaybackSuppressionReason(): Int = player.getPlaybackSuppressionReason()
    override fun isPlaying(): Boolean = player.isPlaying()
    override fun getPlayerError(): PlaybackException? = player.getPlayerError()
    override fun play() = player.play()
    override fun pause() = player.pause()
    override fun setPlayWhenReady(p0: Boolean) = player.setPlayWhenReady(p0)
    override fun getPlayWhenReady(): Boolean = player.getPlayWhenReady()
    override fun setRepeatMode(p0: Int) = player.setRepeatMode(p0)
    override fun getRepeatMode(): Int = player.getRepeatMode()
    override fun setShuffleModeEnabled(p0: Boolean) = player.setShuffleModeEnabled(p0)
    override fun getShuffleModeEnabled(): Boolean = player.getShuffleModeEnabled()
    override fun isLoading(): Boolean = player.isLoading()
    override fun seekToDefaultPosition() = player.seekToDefaultPosition()
    override fun seekToDefaultPosition(p0: Int) = player.seekToDefaultPosition(p0)
    override fun seekTo(p0: Long) = player.seekTo(p0)
    override fun seekTo(p0: Int, p1: Long) = player.seekTo(p0, p1)
    override fun getSeekBackIncrement(): Long = player.getSeekBackIncrement()
    override fun seekBack() = player.seekBack()
    override fun getSeekForwardIncrement(): Long = player.getSeekForwardIncrement()
    override fun seekForward() = player.seekForward()
    override fun hasPreviousMediaItem(): Boolean = player.hasPreviousMediaItem()
    override fun seekToPreviousMediaItem() = player.seekToPreviousMediaItem()
    override fun getMaxSeekToPreviousPosition(): Long = player.getMaxSeekToPreviousPosition()
    override fun seekToPrevious() = player.seekToPrevious()
    override fun hasNextMediaItem(): Boolean = player.hasNextMediaItem()
    override fun seekToNextMediaItem() = player.seekToNextMediaItem()
    override fun seekToNext() = player.seekToNext()
    override fun setPlaybackParameters(p0: PlaybackParameters) = player.setPlaybackParameters(p0)
    override fun setPlaybackSpeed(p0: Float) = player.setPlaybackSpeed(p0)
    override fun getPlaybackParameters(): PlaybackParameters = player.getPlaybackParameters()
    override fun stop() = player.stop()
    override fun release() = player.release()
    override fun getCurrentTracks(): Tracks = player.getCurrentTracks()
    override fun getTrackSelectionParameters(): TrackSelectionParameters = player.getTrackSelectionParameters()
    override fun setTrackSelectionParameters(p0: TrackSelectionParameters) = player.setTrackSelectionParameters(p0)
    override fun getMediaMetadata(): MediaMetadata = player.getMediaMetadata()
    override fun getPlaylistMetadata(): MediaMetadata = player.getPlaylistMetadata()
    override fun setPlaylistMetadata(p0: MediaMetadata) = player.setPlaylistMetadata(p0)
    override fun getCurrentManifest(): Any? = player.getCurrentManifest()
    override fun getCurrentTimeline(): Timeline = player.getCurrentTimeline()
    override fun getCurrentPeriodIndex(): Int = player.getCurrentPeriodIndex()
    override fun getCurrentWindowIndex(): Int = player.getCurrentWindowIndex()
    override fun getCurrentMediaItemIndex(): Int = player.getCurrentMediaItemIndex()
    override fun getNextWindowIndex(): Int = player.getNextWindowIndex()
    override fun getNextMediaItemIndex(): Int = player.getNextMediaItemIndex()
    override fun getPreviousWindowIndex(): Int = player.getPreviousWindowIndex()
    override fun getPreviousMediaItemIndex(): Int = player.getPreviousMediaItemIndex()
    override fun getCurrentMediaItem(): MediaItem? = player.getCurrentMediaItem()
    override fun getMediaItemCount(): Int = player.getMediaItemCount()
    override fun getMediaItemAt(p0: Int): MediaItem = player.getMediaItemAt(p0)
    override fun getDuration(): Long = player.getDuration()
    override fun getCurrentPosition(): Long = player.getCurrentPosition()
    override fun getBufferedPosition(): Long = player.getBufferedPosition()
    override fun getBufferedPercentage(): Int = player.getBufferedPercentage()
    override fun getTotalBufferedDuration(): Long = player.getTotalBufferedDuration()
    override fun isCurrentWindowDynamic(): Boolean = player.isCurrentWindowDynamic()
    override fun isCurrentMediaItemDynamic(): Boolean = player.isCurrentMediaItemDynamic()
    override fun isCurrentWindowLive(): Boolean = player.isCurrentWindowLive()
    override fun isCurrentMediaItemLive(): Boolean = player.isCurrentMediaItemLive()
    override fun getCurrentLiveOffset(): Long = player.getCurrentLiveOffset()
    override fun isCurrentWindowSeekable(): Boolean = player.isCurrentWindowSeekable()
    override fun isCurrentMediaItemSeekable(): Boolean = player.isCurrentMediaItemSeekable()
    override fun isPlayingAd(): Boolean = player.isPlayingAd()
    override fun getCurrentAdGroupIndex(): Int = player.getCurrentAdGroupIndex()
    override fun getCurrentAdIndexInAdGroup(): Int = player.getCurrentAdIndexInAdGroup()
    override fun getContentDuration(): Long = player.getContentDuration()
    override fun getContentPosition(): Long = player.getContentPosition()
    override fun getContentBufferedPosition(): Long = player.getContentBufferedPosition()
    override fun getAudioAttributes(): AudioAttributes = player.getAudioAttributes()
    override fun setVolume(p0: Float) = player.setVolume(p0)
    override fun getVolume(): Float = player.getVolume()
    override fun clearVideoSurface() = player.clearVideoSurface()
    override fun clearVideoSurface(p0: Surface?) = player.clearVideoSurface(p0)
    override fun setVideoSurface(p0: Surface?) = player.setVideoSurface(p0)
    override fun setVideoSurfaceHolder(p0: SurfaceHolder?) = player.setVideoSurfaceHolder(p0)
    override fun clearVideoSurfaceHolder(p0: SurfaceHolder?) = player.clearVideoSurfaceHolder(p0)
    override fun setVideoSurfaceView(p0: SurfaceView?) = player.setVideoSurfaceView(p0)
    override fun clearVideoSurfaceView(p0: SurfaceView?) = player.clearVideoSurfaceView(p0)
    override fun setVideoTextureView(p0: TextureView?) = player.setVideoTextureView(p0)
    override fun clearVideoTextureView(p0: TextureView?) = player.clearVideoTextureView(p0)
    override fun getVideoSize(): VideoSize = player.getVideoSize()
    override fun getSurfaceSize(): Size = player.getSurfaceSize()
    override fun getCurrentCues(): CueGroup = player.getCurrentCues()
    override fun getDeviceInfo(): DeviceInfo = player.getDeviceInfo()
    override fun getDeviceVolume(): Int = player.getDeviceVolume()
    override fun isDeviceMuted(): Boolean = player.isDeviceMuted()
    override fun setDeviceVolume(p0: Int) = player.setDeviceVolume(p0)
    override fun setDeviceVolume(p0: Int, p1: Int) = player.setDeviceVolume(p0, p1)
    override fun increaseDeviceVolume() = player.increaseDeviceVolume()
    override fun increaseDeviceVolume(p0: Int) = player.increaseDeviceVolume(p0)
    override fun decreaseDeviceVolume() = player.decreaseDeviceVolume()
    override fun decreaseDeviceVolume(p0: Int) = player.decreaseDeviceVolume(p0)
    override fun setDeviceMuted(p0: Boolean) = player.setDeviceMuted(p0)
    override fun setDeviceMuted(p0: Boolean, p1: Int) = player.setDeviceMuted(p0, p1)
    override fun setAudioAttributes(p0: AudioAttributes, p1: Boolean) = player.setAudioAttributes(p0, p1)

    private inner class Relay : Player.Listener {
        private inline fun each(call: (Player.Listener) -> Unit) = listeners.forEach(call)

        override fun onEvents(p0: Player, p1: Player.Events) = each { it.onEvents(this@SwitchingPlayer, p1) }
        override fun onTimelineChanged(p0: Timeline, p1: Int) = each { it.onTimelineChanged(p0, p1) }
        override fun onMediaItemTransition(p0: MediaItem?, p1: Int) = each { it.onMediaItemTransition(p0, p1) }
        override fun onTracksChanged(p0: Tracks) = each { it.onTracksChanged(p0) }
        override fun onMediaMetadataChanged(p0: MediaMetadata) = each { it.onMediaMetadataChanged(p0) }
        override fun onPlaylistMetadataChanged(p0: MediaMetadata) = each { it.onPlaylistMetadataChanged(p0) }
        override fun onIsLoadingChanged(p0: Boolean) = each { it.onIsLoadingChanged(p0) }
        override fun onLoadingChanged(p0: Boolean) = each { it.onLoadingChanged(p0) }
        override fun onAvailableCommandsChanged(p0: Player.Commands) = each { it.onAvailableCommandsChanged(p0) }
        override fun onTrackSelectionParametersChanged(p0: TrackSelectionParameters) = each { it.onTrackSelectionParametersChanged(p0) }
        override fun onPlayerStateChanged(p0: Boolean, p1: Int) = each { it.onPlayerStateChanged(p0, p1) }
        override fun onPlaybackStateChanged(p0: Int) = each { it.onPlaybackStateChanged(p0) }
        override fun onPlayWhenReadyChanged(p0: Boolean, p1: Int) = each { it.onPlayWhenReadyChanged(p0, p1) }
        override fun onPlaybackSuppressionReasonChanged(p0: Int) = each { it.onPlaybackSuppressionReasonChanged(p0) }
        override fun onIsPlayingChanged(p0: Boolean) = each { it.onIsPlayingChanged(p0) }
        override fun onRepeatModeChanged(p0: Int) = each { it.onRepeatModeChanged(p0) }
        override fun onShuffleModeEnabledChanged(p0: Boolean) = each { it.onShuffleModeEnabledChanged(p0) }
        override fun onPlayerError(p0: PlaybackException) = each { it.onPlayerError(p0) }
        override fun onPlayerErrorChanged(p0: PlaybackException?) = each { it.onPlayerErrorChanged(p0) }
        override fun onPositionDiscontinuity(p0: Int) = each { it.onPositionDiscontinuity(p0) }
        override fun onPositionDiscontinuity(p0: Player.PositionInfo, p1: Player.PositionInfo, p2: Int) = each { it.onPositionDiscontinuity(p0, p1, p2) }
        override fun onPlaybackParametersChanged(p0: PlaybackParameters) = each { it.onPlaybackParametersChanged(p0) }
        override fun onSeekBackIncrementChanged(p0: Long) = each { it.onSeekBackIncrementChanged(p0) }
        override fun onSeekForwardIncrementChanged(p0: Long) = each { it.onSeekForwardIncrementChanged(p0) }
        override fun onMaxSeekToPreviousPositionChanged(p0: Long) = each { it.onMaxSeekToPreviousPositionChanged(p0) }
        override fun onAudioSessionIdChanged(p0: Int) = each { it.onAudioSessionIdChanged(p0) }
        override fun onAudioAttributesChanged(p0: AudioAttributes) = each { it.onAudioAttributesChanged(p0) }
        override fun onSkipSilenceEnabledChanged(p0: Boolean) = each { it.onSkipSilenceEnabledChanged(p0) }
        override fun onDeviceInfoChanged(p0: DeviceInfo) = each { it.onDeviceInfoChanged(p0) }
        override fun onDeviceVolumeChanged(p0: Int, p1: Boolean) = each { it.onDeviceVolumeChanged(p0, p1) }
        override fun onVideoSizeChanged(p0: VideoSize) = each { it.onVideoSizeChanged(p0) }
        override fun onSurfaceSizeChanged(p0: Int, p1: Int) = each { it.onSurfaceSizeChanged(p0, p1) }
        override fun onRenderedFirstFrame() = each { it.onRenderedFirstFrame() }
        override fun onCues(p0: List<Cue>) = each { it.onCues(p0) }
        override fun onCues(p0: CueGroup) = each { it.onCues(p0) }
        override fun onMetadata(p0: Metadata) = each { it.onMetadata(p0) }
    }
}
