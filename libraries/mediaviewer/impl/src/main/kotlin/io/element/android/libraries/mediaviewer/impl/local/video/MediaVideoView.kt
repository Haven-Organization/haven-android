/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2024, 2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.mediaviewer.impl.local.video

import android.annotation.SuppressLint
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Player.STATE_ENDED
import androidx.media3.common.Player.STATE_IDLE
import androidx.media3.common.Player.STATE_READY
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import io.element.android.compound.theme.ElementTheme
import io.element.android.libraries.audio.api.AudioFocus
import io.element.android.libraries.designsystem.preview.ElementPreview
import io.element.android.libraries.designsystem.preview.PreviewsDayNight
import io.element.android.libraries.designsystem.text.toDp
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.utils.KeepScreenOn
import io.element.android.libraries.designsystem.utils.OnLifecycleEvent
import io.element.android.libraries.mediaviewer.api.local.LocalMedia
import io.element.android.libraries.mediaviewer.impl.local.LocalMediaViewState
import io.element.android.libraries.mediaviewer.impl.local.PlayableState
import io.element.android.libraries.mediaviewer.impl.local.player.HavenVideoStreams
import io.element.android.libraries.mediaviewer.impl.local.player.MediaPlayerControllerState
import io.element.android.libraries.mediaviewer.impl.local.player.MediaPlayerControllerView
import io.element.android.libraries.mediaviewer.impl.local.player.rememberExoPlayer
import io.element.android.libraries.mediaviewer.impl.local.player.seekToEnsurePlaying
import io.element.android.libraries.mediaviewer.impl.local.player.togglePlay
import io.element.android.libraries.mediaviewer.impl.local.rememberLocalMediaViewState
import io.element.android.libraries.mediaviewer.impl.pip.HavenPipPlayerHandoff
import io.element.android.libraries.mediaviewer.impl.pip.HavenPlaybackPositions
import io.element.android.libraries.mediaviewer.impl.pip.HavenViewerVideoPlayers
import io.element.android.libraries.ui.strings.CommonStrings
import io.element.android.libraries.ui.utils.a11y.isTalkbackActive
import kotlinx.coroutines.delay
import me.saket.telephoto.zoomable.zoomable
import timber.log.Timber
import kotlin.time.Duration.Companion.seconds

@SuppressLint("UnsafeOptInUsageError")
@Composable
fun MediaVideoView(
    isDisplayed: Boolean,
    localMediaViewState: LocalMediaViewState,
    bottomPaddingInPixels: Int,
    localMedia: LocalMedia?,
    autoplay: Boolean,
    audioFocus: AudioFocus?,
    forPreview: Boolean,
    modifier: Modifier = Modifier,
    startPositionMs: Long? = null,
    pipHandoff: HavenPipPlayerHandoff.Handoff? = null,
) {
    // Haven: back from Picture-in-Picture, its player is used as it is, still playing
    val exoPlayer = pipHandoff?.player ?: rememberExoPlayer(forAudioOnly = false)
    ExoPlayerMediaVideoView(
        isDisplayed = isDisplayed,
        localMediaViewState = localMediaViewState,
        bottomPaddingInPixels = bottomPaddingInPixels,
        exoPlayer = exoPlayer,
        localMedia = localMedia,
        autoplay = autoplay,
        audioFocus = audioFocus,
        forPreview = forPreview,
        modifier = modifier,
        startPositionMs = startPositionMs,
        pipHandoff = pipHandoff,
    )
}

@SuppressLint("UnsafeOptInUsageError")
@Composable
private fun ExoPlayerMediaVideoView(
    isDisplayed: Boolean,
    localMediaViewState: LocalMediaViewState,
    bottomPaddingInPixels: Int,
    exoPlayer: ExoPlayer,
    localMedia: LocalMedia?,
    autoplay: Boolean,
    audioFocus: AudioFocus?,
    forPreview: Boolean,
    modifier: Modifier = Modifier,
    startPositionMs: Long? = null,
    pipHandoff: HavenPipPlayerHandoff.Handoff? = null,
) {
    val adopted = pipHandoff != null
    if (adopted) {
        // Its first frame has long been shown: no thumbnail over it while the viewer's own copy of the media loads
        localMediaViewState.isReady = true
    }
    var mediaPlayerControllerState: MediaPlayerControllerState by remember {
        mutableStateOf(
            MediaPlayerControllerState(
                isVisible = true,
                // Haven: a player from Picture-in-Picture is already going
                isPlaying = adopted && exoPlayer.isPlaying,
                isReady = adopted && exoPlayer.playbackState == STATE_READY,
                progressInMillis = if (adopted) exoPlayer.currentPosition.coerceAtLeast(0) else 0,
                durationInMillis = if (adopted) exoPlayer.duration.coerceAtLeast(0) else 0,
                canMute = true,
                isMuted = false,
                seekingToMillis = null,
                playbackSpeed = exoPlayer.playbackParameters.speed,
            )
        )
    }

    val playableState: PlayableState.Playable by remember {
        derivedStateOf {
            PlayableState.Playable(
                isShowingControls = mediaPlayerControllerState.isVisible,
            )
        }
    }

    localMediaViewState.playableState = playableState

    val currentLocalMedia by rememberUpdatedState(localMedia)
    val playerListener = remember {
        object : Player.Listener {
            override fun onRenderedFirstFrame() {
                localMediaViewState.isReady = true
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                mediaPlayerControllerState = mediaPlayerControllerState.copy(
                    isPlaying = isPlaying,
                )
            }

            override fun onVolumeChanged(volume: Float) {
                mediaPlayerControllerState = mediaPlayerControllerState.copy(
                    isMuted = volume == 0f,
                )
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE) {
                    exoPlayer.duration.takeIf { it >= 0 }
                        ?.let {
                            mediaPlayerControllerState = mediaPlayerControllerState.copy(
                                durationInMillis = it,
                            )
                        }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                mediaPlayerControllerState = mediaPlayerControllerState.copy(
                    isReady = playbackState == STATE_READY,
                )
            }

            override fun onPlayerError(error: PlaybackException) {
                super.onPlayerError(error)
                Timber.w(error, "Player error")
                val streamUri = currentLocalMedia?.uri?.takeIf { HavenVideoStreams.isStream(it) }
                // The ERROR_CODE_IO_* codes are 2xxx
                if (streamUri != null && error.errorCode / 1000 == PlaybackException.ERROR_CODE_IO_UNSPECIFIED / 1000) {
                    // Haven: the server couldn't stream it, download it whole instead
                    HavenVideoStreams.onPlaybackFailed(streamUri)
                    return
                }
                if (error is ExoPlaybackException && error.cause is ParserException) {
                    // The cause can be:
                    // androidx.media3.common.ParserException: Invalid NAL length {contentIsMalformed=true, dataType=1}
                    // This has been observed when the user wants to play a second time a recorded video.
                    // Workaround the issue #6956, start the playback again
                    exoPlayer.prepare()
                    exoPlayer.play()
                }
            }
        }
    }

    // Haven: Picture-in-Picture can take the player away, still playing: it's no longer the viewer's to pause or release then
    val givenAway = remember { booleanArrayOf(false) }
    if (localMedia?.uri != null) {
        DisposableEffect(localMedia.uri) {
            val uri = localMedia.uri
            val taker = HavenViewerVideoPlayers.Taker {
                val state = exoPlayer.playbackState
                if (givenAway[0] || exoPlayer.isReleased || exoPlayer.currentMediaItem == null || state == STATE_IDLE || state == STATE_ENDED) {
                    null
                } else {
                    givenAway[0] = true
                    exoPlayer.removeListener(playerListener)
                    // Back from Picture-in-Picture before: its file or stream goes along too
                    HavenPipPlayerHandoff.Handoff(exoPlayer, release = { pipHandoff?.release?.invoke() })
                }
            }
            HavenViewerVideoPlayers.register(uri, taker)
            onDispose { HavenViewerVideoPlayers.unregister(uri, taker) }
        }
    }

    var autoHideController by remember { mutableIntStateOf(0) }

    val isTalkbackActive = isTalkbackActive()
    LaunchedEffect(autoHideController, isTalkbackActive) {
        if (isTalkbackActive) {
            // Ensure that the controller is always visible when talkback is active
            mediaPlayerControllerState = mediaPlayerControllerState.copy(
                isVisible = true,
            )
        } else {
            delay(5.seconds)
            if (exoPlayer.isPlaying) {
                mediaPlayerControllerState = mediaPlayerControllerState.copy(
                    isVisible = false,
                )
            }
        }
    }

    if (adopted) {
        // Haven: it already plays the video, from Picture-in-Picture's copy of it; setting it again would start it over
    } else if (localMedia?.uri != null) {
        LaunchedEffect(localMedia.uri) {
            val mediaItem = MediaItem.fromUri(localMedia.uri)
            // Haven: back from Picture-in-Picture, where it got to
            if (startPositionMs != null) exoPlayer.setMediaItem(mediaItem, startPositionMs) else exoPlayer.setMediaItem(mediaItem)
        }
    } else {
        exoPlayer.setMediaItems(emptyList())
    }
    KeepScreenOn(mediaPlayerControllerState.isPlaying)
    Box(
        modifier = modifier
            .background(ElementTheme.colors.bgSubtlePrimary),
    ) {
        val context = LocalContext.current
        if (LocalInspectionMode.current) {
            Text(
                modifier = Modifier
                    .background(ElementTheme.colors.bgSubtlePrimary)
                    .align(Alignment.Center),
                text = "A Video Player will render here",
            )
        } else {
            val videoDescription = if (forPreview) {
                stringResource(CommonStrings.a11y_video_preview)
            } else {
                stringResource(CommonStrings.common_video)
            }
            AndroidView(
                modifier = Modifier
                    .fillMaxSize()
                    .zoomable(
                        state = localMediaViewState.zoomableState,
                        onClick = {
                            autoHideController++
                            mediaPlayerControllerState = mediaPlayerControllerState.copy(
                                isVisible = !mediaPlayerControllerState.isVisible,
                            )
                        }
                    ),
                factory = {
                    PlayerView(context).apply {
                        player = exoPlayer
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                        useController = false
                        contentDescription = videoDescription
                    }
                },
                onRelease = { playerView ->
                    playerView.player = null
                },
            )
        }
        if (localMedia != null) {
            MediaPlayerControllerView(
                state = mediaPlayerControllerState,
                onTogglePlay = {
                    autoHideController++
                    exoPlayer.togglePlay()
                },
                onSeekChange = {
                    autoHideController++
                    mediaPlayerControllerState = mediaPlayerControllerState.copy(
                        seekingToMillis = it.toLong(),
                    )
                    exoPlayer.seekToEnsurePlaying(it.toLong())
                },
                onToggleMute = {
                    autoHideController++
                    exoPlayer.volume = if (exoPlayer.volume == 1f) 0f else 1f
                },
                audioFocus = audioFocus,
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .padding(bottom = bottomPaddingInPixels.toDp()),
            )
        }
    }

    LaunchedEffect(exoPlayer.isPlaying) {
        if (exoPlayer.isPlaying) {
            while (true) {
                val position = exoPlayer.currentPosition
                // Haven: for Picture-in-Picture to carry on from here
                currentLocalMedia?.uri?.let { HavenPlaybackPositions[it] = position }
                val seekingTo = mediaPlayerControllerState.seekingToMillis
                mediaPlayerControllerState = mediaPlayerControllerState.copy(
                    progressInMillis = position,
                    seekingToMillis = if (seekingTo != null && position >= seekingTo) null else seekingTo,
                )
                delay(200)
            }
        } else {
            // Ensure we render the final state
            val position = exoPlayer.currentPosition
            currentLocalMedia?.uri?.let { HavenPlaybackPositions[it] = position }
            val seekingTo = mediaPlayerControllerState.seekingToMillis
            mediaPlayerControllerState = mediaPlayerControllerState.copy(
                progressInMillis = position,
                seekingToMillis = if (seekingTo != null && position >= seekingTo) null else seekingTo,
            )
        }
    }

    ExoPlayerLifecycleHelper(
        exoPlayer = exoPlayer,
        // Haven: one from Picture-in-Picture is played or paused as it was there
        autoplay = autoplay && !adopted,
        isDisplayed = isDisplayed,
        playerListener = playerListener,
        mediaPlayerControllerState = mediaPlayerControllerState,
        onReleased = { pipHandoff?.release?.invoke() },
        isGivenAway = { givenAway[0] },
    )
}

@OptIn(UnstableApi::class)
@Composable
private fun ExoPlayerLifecycleHelper(
    exoPlayer: ExoPlayer,
    autoplay: Boolean,
    isDisplayed: Boolean,
    playerListener: Player.Listener,
    mediaPlayerControllerState: MediaPlayerControllerState,
    onReleased: () -> Unit = {},
    isGivenAway: () -> Boolean = { false },
) {
    // Prepare and release the exoPlayer with the composable lifecycle
    DisposableEffect(Unit) {
        Timber.d("ExoPlayerMediaVideoView DisposableEffect: initializing exoPlayer")
        exoPlayer.addListener(playerListener)
        exoPlayer.prepare()

        onDispose {
            Timber.d("Disposing exoplayer")
            if (isGivenAway()) {
                // Haven: Picture-in-Picture plays it now, and lets go of it and its file
                return@onDispose
            }
            if (!exoPlayer.isReleased) {
                exoPlayer.removeListener(playerListener)
                exoPlayer.release()
            }
            onReleased()
        }
    }

    var needsAutoPlay by remember { mutableStateOf(autoplay) }
    LaunchedEffect(needsAutoPlay, isDisplayed, mediaPlayerControllerState.isReady) {
        if (isGivenAway()) return@LaunchedEffect
        val isReadyAndNotPlaying = mediaPlayerControllerState.isReady && !mediaPlayerControllerState.isPlaying
        if (needsAutoPlay && isDisplayed && isReadyAndNotPlaying) {
            // When displayed, start autoplaying
            exoPlayer.play()
            needsAutoPlay = false
        } else if (!isDisplayed && mediaPlayerControllerState.isPlaying) {
            // If not displayed, make sure to pause the video
            exoPlayer.pause()
        }
    }

    // Pause playback when lifecycle is paused
    OnLifecycleEvent { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE && exoPlayer.isPlaying && !isGivenAway()) {
            exoPlayer.pause()
        }
    }
}

@PreviewsDayNight
@Composable
internal fun MediaVideoViewPreview() = ElementPreview {
    MediaVideoView(
        isDisplayed = true,
        modifier = Modifier.fillMaxSize(),
        bottomPaddingInPixels = 0,
        localMediaViewState = rememberLocalMediaViewState(),
        localMedia = null,
        audioFocus = null,
        autoplay = false,
        forPreview = false,
    )
}
