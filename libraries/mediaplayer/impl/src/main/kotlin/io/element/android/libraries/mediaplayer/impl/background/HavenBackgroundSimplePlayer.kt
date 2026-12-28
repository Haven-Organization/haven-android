/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.mediaplayer.impl.background

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import io.element.android.libraries.mediaplayer.impl.SimplePlayer

/**
 * Haven: voice messages played by [HavenAudioPlaybackService], so they keep playing after leaving the room, with a media
 * notification. Releasing this one only stops listening: what's playing carries on.
 */
class HavenBackgroundSimplePlayer(
    private val context: Context,
    private val title: String,
) : SimplePlayer {
    private val listeners = mutableListOf<Pair<SimplePlayer.Listener, Player.Listener>>()
    private val player: Player? get() = HavenAudio.player

    override val handlesAudioFocus: Boolean = true

    override suspend fun connect() {
        HavenAudio.awaitPlayer(context)
    }

    override fun addListener(listener: SimplePlayer.Listener) {
        val playerListener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) = listener.onIsPlayingChanged(isPlaying)
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = listener.onMediaItemTransition(mediaItem)
            override fun onPlaybackStateChanged(playbackState: Int) = listener.onPlaybackStateChanged(playbackState)
        }
        listeners += listener to playerListener
        HavenAudio.addListener(playerListener)
        // What's playing already, like a voice message still playing since the room was left; once the listener's owner
        // is set up
        Handler(Looper.getMainLooper()).post {
            val player = player ?: return@post
            if (listeners.none { it.first === listener }) return@post
            val item = player.currentMediaItem ?: return@post
            listener.onMediaItemTransition(item)
            listener.onPlaybackStateChanged(player.playbackState)
            listener.onIsPlayingChanged(player.isPlaying)
        }
    }

    override val currentPosition: Long get() = player?.currentPosition ?: 0L
    override val playbackState: Int get() = player?.playbackState ?: Player.STATE_IDLE
    override val duration: Long get() = player?.duration ?: C.TIME_UNSET

    override fun clearMediaItems() {
        player?.clearMediaItems()
    }

    override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) {
        // Voice messages' files are kept in their cache: nothing to let go of
        HavenAudio.replaceRelease(null)
        val item = if (mediaItem.mediaMetadata.title == null) {
            mediaItem.buildUpon().setMediaMetadata(MediaMetadata.Builder().setTitle(title).build()).build()
        } else {
            mediaItem
        }
        player?.setMediaItem(item, startPositionMs)
    }

    override fun getCurrentMediaItem(): MediaItem? = player?.currentMediaItem

    override fun prepare() {
        player?.prepare()
    }

    override fun play() {
        player?.play()
    }

    override fun isPlaying(): Boolean = player?.isPlaying ?: false

    override fun pause() {
        player?.pause()
    }

    override fun seekTo(positionMs: Long) {
        player?.seekTo(positionMs)
    }

    override fun setPlaybackSpeed(speed: Float) {
        player?.let { it.playbackParameters = it.playbackParameters.withSpeed(speed) }
    }

    override fun release() {
        listeners.forEach { (listener, playerListener) ->
            HavenAudio.removeListener(playerListener)
            // Stops its owner following the position, as it no longer hears when playing stops
            listener.onIsPlayingChanged(false)
        }
        listeners.clear()
    }
}
