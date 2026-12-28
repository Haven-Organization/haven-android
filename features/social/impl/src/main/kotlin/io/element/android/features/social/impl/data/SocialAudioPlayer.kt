/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.media.MediaSource
import io.element.android.libraries.mediaplayer.impl.background.HavenAudio
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.File

/**
 * Haven: plays a post's audio file right in the post, like Haven Desktop's audio player. It plays in the app's
 * background player (with a media notification), so it keeps playing while the app is used; one at a time, with voice
 * messages and the media viewer's audio too.
 */
@SingleIn(SessionScope::class)
@Inject
class SocialAudioPlayer(
    @ApplicationContext private val context: Context,
    private val matrixClient: MatrixClient,
    @SessionCoroutineScope private val scope: CoroutineScope,
) {
    data class State(
        /** Which audio (its media URL), see [toggle]. */
        val key: String,
        val isLoading: Boolean = true,
        val isPlaying: Boolean = false,
        val positionMs: Long = 0,
        val durationMs: Long? = null,
        val failed: Boolean = false,
    )

    private val _state = MutableStateFlow<State?>(null)

    /** The audio playing or paused, if any. */
    val state: StateFlow<State?> = _state.asStateFlow()

    private var job: Job? = null
    private var ticker: Job? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = update()
    }

    init {
        HavenAudio.addListener(listener)
    }

    /** Plays [key]'s audio ([source]), or pauses or resumes it if it's the current one. */
    fun toggle(key: String, source: MediaSource, mimeType: String?, filename: String?, durationMs: Long?) {
        val current = _state.value
        val player = HavenAudio.player?.takeIf { it.currentMediaItem?.mediaId == key }
        if (current?.key == key && !current.failed) {
            if (current.isLoading && player == null) return
            if (player != null) {
                if (player.isPlaying) {
                    player.pause()
                } else {
                    if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                    if (player.playbackState == Player.STATE_IDLE) player.prepare()
                    player.play()
                }
                return
            }
        }
        job?.cancel()
        _state.value = State(key = key, durationMs = durationMs)
        job = scope.launch {
            val media = matrixClient.matrixMediaLoader.downloadMediaFile(source, mimeType, filename)
                .onFailure { Timber.w(it, "Couldn't load a post's audio") }
                .getOrNull()
            if (media == null) {
                _state.value = _state.value?.takeIf { it.key == key }?.copy(isLoading = false, failed = true)
                return@launch
            }
            if (_state.value?.key != key) {
                media.close()
                return@launch
            }
            val item = MediaItem.Builder()
                .setUri(Uri.fromFile(File(media.path())))
                .setMediaId(key)
                .setMimeType(mimeType)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(filename).build())
                .build()
            HavenAudio.play(context, item, 0L, release = media::close)
            startTicker()
        }
    }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                update()
                delay(200)
            }
        }
    }

    private fun update() {
        val current = _state.value ?: return
        val player = HavenAudio.player
        val item = player?.currentMediaItem
        if (player == null || item?.mediaId != current.key) {
            // Something else plays now (or the player's gone), unless this one's still loading
            if (!current.isLoading || item != null && job?.isActive != true) {
                _state.value = null
                ticker?.cancel()
            }
            return
        }
        _state.value = current.copy(
            isLoading = player.playbackState == Player.STATE_BUFFERING,
            isPlaying = player.isPlaying,
            positionMs = if (player.playbackState == Player.STATE_ENDED) 0 else player.currentPosition,
            durationMs = player.duration.takeIf { it > 0 } ?: current.durationMs,
            failed = player.playerError != null,
        )
        if (player.isPlaying) startTicker() else ticker?.cancel()
    }

    /** Moves the current audio [key] to [fraction] of the way through. */
    fun seek(key: String, fraction: Float) {
        val player = HavenAudio.player?.takeIf { it.currentMediaItem?.mediaId == key } ?: return
        val duration = player.duration.takeIf { it > 0 } ?: return
        player.seekTo((duration * fraction.coerceIn(0f, 1f)).toLong())
        update()
    }
}
