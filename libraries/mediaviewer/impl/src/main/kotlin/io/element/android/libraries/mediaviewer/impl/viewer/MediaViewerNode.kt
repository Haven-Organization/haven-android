/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.mediaviewer.impl.viewer

import io.element.android.libraries.deeplink.api.DeepLinkCreator
import io.element.android.libraries.matrix.api.room.BaseRoom
import io.element.android.libraries.mediaviewer.api.HavenVideoPip
import io.element.android.libraries.mediaplayer.impl.background.HavenBackgroundAudio
import io.element.android.libraries.mediaviewer.impl.pip.HavenPlaybackPositions
import io.element.android.libraries.mediaviewer.impl.pip.HavenVideoPipActivity
import io.element.android.libraries.mediaviewer.impl.pip.HavenViewerVideoPlayers
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import chat.schildi.theme.ForcedDarkScTheme
import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.plugin.Plugin
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedInject
import io.element.android.annotations.ContributesNode
import io.element.android.compound.colors.SemanticColorsLightDark
import io.element.android.compound.theme.ForcedDarkElementTheme
import io.element.android.features.contentscanner.api.ContentScannerService
import io.element.android.features.enterprise.api.EnterpriseService
import io.element.android.features.viewfolder.api.TextFileViewer
import io.element.android.libraries.architecture.callback
import io.element.android.libraries.architecture.inputs
import io.element.android.libraries.audio.api.AudioFocus
import io.element.android.libraries.core.coroutine.CoroutineDispatchers
import io.element.android.libraries.di.RoomScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.matrix.api.media.MatrixMediaLoader
import io.element.android.libraries.matrix.api.timeline.Timeline
import io.element.android.libraries.matrix.ui.media.contentvalidation.EventContentValidationCache
import io.element.android.libraries.matrix.ui.media.contentvalidation.NoopContentValidationState
import io.element.android.libraries.mediaviewer.api.MediaViewerEntryPoint
import io.element.android.libraries.mediaviewer.api.local.LocalMediaFactory
import io.element.android.libraries.mediaviewer.impl.datasource.FocusedTimelineMediaGalleryDataSourceFactory
import io.element.android.libraries.mediaviewer.impl.datasource.TimelineMediaGalleryDataSource
import io.element.android.libraries.mediaviewer.impl.local.player.HavenVideoStreams
import io.element.android.libraries.mediaviewer.impl.model.hasEvent
import io.element.android.services.toolbox.api.systemclock.SystemClock
import kotlinx.coroutines.CompletableDeferred

@ContributesNode(RoomScope::class)
@AssistedInject
class MediaViewerNode(
    @Assisted buildContext: BuildContext,
    @Assisted plugins: List<Plugin>,
    presenterFactory: MediaViewerPresenter.Factory,
    timelineMediaGalleryDataSource: TimelineMediaGalleryDataSource,
    focusedTimelineMediaGalleryDataSourceFactory: FocusedTimelineMediaGalleryDataSourceFactory,
    mediaLoader: MatrixMediaLoader,
    localMediaFactory: LocalMediaFactory,
    coroutineDispatchers: CoroutineDispatchers,
    systemClock: SystemClock,
    pagerKeysHandler: PagerKeysHandler,
    private val textFileViewer: TextFileViewer,
    private val audioFocus: AudioFocus,
    private val sessionId: SessionId,
    private val enterpriseService: EnterpriseService,
    contentScannerService: ContentScannerService,
    contentValidationCache: EventContentValidationCache,
    matrixClient: MatrixClient,
    @ApplicationContext private val context: Context,
    private val room: BaseRoom,
    private val deepLinkCreator: DeepLinkCreator,
) : Node(buildContext, plugins = plugins),
    MediaViewerNavigator {
    private val callback: MediaViewerEntryPoint.Callback = callback()
    private val inputs = inputs<MediaViewerEntryPoint.Params>()

    override fun onViewInTimelineClick(eventId: EventId) {
        callback.viewInTimeline(eventId)
    }

    override fun onForwardClick(eventId: EventId) {
        callback.forwardEvent(eventId)
    }

    override fun onItemDeleted() {
        callback.onDone()
    }

    private val mediaGallerySource = when (inputs) {
        is MediaViewerEntryPoint.Params.Avatar ->
            SingleMediaGalleryDataSource.createFrom(inputs)
        is MediaViewerEntryPoint.Params.EventGallery ->
            GalleryMediaGalleryDataSource.createFrom(
                eventId = inputs.eventId,
                galleryItems = inputs.galleryItems,
                galleryInfo = inputs.galleryInfo,
                contentValidationState = inputs.eventId?.let { contentValidationCache[it] } ?: NoopContentValidationState(),
            )
        is MediaViewerEntryPoint.Params.RoomMedia -> {
            val eventId = inputs.eventId
            if (eventId == null) {
                // Local echo, the viewer will not be focused on the item
                timelineMediaGalleryDataSource
            } else {
                // Can we use a specific timeline?
                val timelineMode = inputs.mode.getTimelineMode()
                when (timelineMode) {
                    Timeline.Mode.Live,
                    is Timeline.Mode.FocusedOnEvent,
                    is Timeline.Mode.Thread -> {
                        // Does timelineMediaGalleryDataSource knows the eventId?
                        val lastData = timelineMediaGalleryDataSource.getLastData().dataOrNull()
                        val isEventKnown = lastData?.hasEvent(eventId) == true
                        if (isEventKnown) {
                            timelineMediaGalleryDataSource
                        } else {
                            focusedTimelineMediaGalleryDataSourceFactory.createFor(
                                eventId = eventId,
                                mediaItem = inputs.toMediaItem(contentValidationCache[eventId]),
                                onlyPinnedEvents = false,
                            )
                        }
                    }
                    Timeline.Mode.PinnedEvents -> {
                        focusedTimelineMediaGalleryDataSourceFactory.createFor(
                            eventId = eventId,
                            mediaItem = inputs.toMediaItem(contentValidationCache[eventId]),
                            onlyPinnedEvents = true,
                        )
                    }
                    Timeline.Mode.Media -> timelineMediaGalleryDataSource
                    // null should not happen, input should be MediaViewerEntryPoint.Params.EventGallery in this case
                    null -> timelineMediaGalleryDataSource
                }
            }
        }
    }

    private val dataSource = MediaViewerDataSource(
        mode = when (inputs) {
            is MediaViewerEntryPoint.Params.Avatar ->
                MediaViewerEntryPoint.MediaViewerMode.TimelineImagesAndVideos(Timeline.Mode.Media)
            is MediaViewerEntryPoint.Params.EventGallery ->
                MediaViewerEntryPoint.MediaViewerMode.EventGallery
            is MediaViewerEntryPoint.Params.RoomMedia ->
                inputs.mode
        },
        coroutineScope = lifecycleScope,
        dispatcher = coroutineDispatchers.computation,
        galleryDataSource = mediaGallerySource,
        mediaLoader = mediaLoader,
        localMediaFactory = localMediaFactory,
        systemClock = systemClock,
        pagerKeysHandler = pagerKeysHandler,
        contentScannerService = contentScannerService,
        contentValidationCache = contentValidationCache,
        streamCredentials = { matrixClient.havenRawCredentials().getOrNull() },
        cachedStreamFile = { uri, filename -> HavenVideoStreams.copyFromCache(context, uri, filename) },
        deleteCachedStreamFile = HavenVideoStreams::deleteCopy,
    )

    private val presenter = presenterFactory.create(
        inputs = inputs,
        navigator = this,
        dataSource = dataSource,
    )

    // Haven: back from Picture-in-Picture, where the video got to
    private val resumePosition = (inputs as? MediaViewerEntryPoint.Params.RoomMedia)?.mediaSource?.safeUrl
        ?.let { url -> HavenVideoPip.takeResumePosition(url)?.let { url to it } }

    /**
     * Haven: plays [data]'s video in Picture-in-Picture, from where it's up to, and closes the viewer. With Picture-in-Picture
     * turned off for the app, the button opens its switch in Android's settings instead; started [automatic]ally (by the
     * setting), the video just stays in the viewer.
     */
    private fun startPictureInPicture(data: MediaViewerPageData.MediaViewerData, automatic: Boolean) {
        val uri = data.downloadedMedia.value.dataOrNull()?.uri ?: return
        if (!HavenVideoPipActivity.isAllowed(context)) {
            if (!automatic) HavenVideoPipActivity.openSettings(context)
            return
        }
        val video = HavenVideoPip.Video(
            sessionId = sessionId,
            roomId = room.roomId,
            eventId = data.eventId,
            mode = (inputs as? MediaViewerEntryPoint.Params.RoomMedia)?.mode
                ?: MediaViewerEntryPoint.MediaViewerMode.TimelineImagesAndVideos(Timeline.Mode.Live),
            mediaInfo = data.mediaInfo,
            mediaSource = data.mediaSource,
            thumbnailSource = data.thumbnailSource,
            blurHash = (inputs as? MediaViewerEntryPoint.Params.RoomMedia)?.takeIf { it.mediaSource == data.mediaSource }?.blurHash,
        )
        // The viewer's player itself, still playing, so the video doesn't stop and load again
        val handoff = HavenViewerVideoPlayers.take(uri)
        val releaseMedia = dataSource.handOver(data.mediaSource)
        HavenVideoPipActivity.start(
            context,
            HavenVideoPipActivity.Session(
                video = video,
                media = CompletableDeferred(uri),
                positionMs = HavenPlaybackPositions[uri],
                aspectRatio = handoff?.player?.videoSize?.takeIf { it.width > 0 && it.height > 0 }?.let { it.width.toFloat() / it.height },
                openRoom = HavenVideoPipActivity.openRoomIntent(context, deepLinkCreator, sessionId, room.roomId),
                release = {
                    releaseMedia()
                    handoff?.release?.invoke()
                },
                player = handoff?.player,
            ),
        )
        callback.onDone()
    }

    /** Haven: hands [data]'s audio over to the background player, from where it's up to, and closes the viewer. */
    private fun playInBackground(data: MediaViewerPageData.MediaViewerData) {
        val uri = data.downloadedMedia.value.dataOrNull()?.uri ?: return
        HavenBackgroundAudio.play(
            context = context,
            uri = uri,
            title = data.mediaInfo.filename,
            artist = data.mediaInfo.senderName,
            positionMs = HavenPlaybackPositions[uri],
            release = dataSource.handOver(data.mediaSource),
        )
        callback.onDone()
    }

    /** Haven: leaves the viewer; audio playing carries on in the background, like when leaving Social's audio. */
    private fun onBack(state: MediaViewerState) {
        val playing = HavenPlaybackPositions.playingAudio
        val data = playing?.let { uri ->
            state.listData.filterIsInstance<MediaViewerPageData.MediaViewerData>()
                .firstOrNull { it.downloadedMedia.value.dataOrNull()?.uri == uri }
        }
        if (data != null) {
            HavenPlaybackPositions.playingAudio = null
            playInBackground(data)
        } else {
            callback.onDone()
        }
    }

    @Composable
    override fun View(modifier: Modifier) {
        /*
        val colors by remember {
            enterpriseService.semanticColorsFlow(sessionId = sessionId)
        }.collectAsState(SemanticColorsLightDark.default)
        ForcedDarkElementTheme(
            colors = colors,
        ) {
        */
        ForcedDarkScTheme {
            val state = presenter.present()
            MediaViewerView(
                state = state,
                textFileViewer = textFileViewer,
                modifier = modifier,
                audioFocus = audioFocus,
                onBackClick = { onBack(state) },
                onPictureInPicture = ::startPictureInPicture.takeIf { HavenVideoPipActivity.isSupported(context) && inputs !is MediaViewerEntryPoint.Params.Avatar },
                resumePosition = resumePosition,
                onPlayInBackground = ::playInBackground,
            )
        }
    }
}

internal fun MediaViewerEntryPoint.MediaViewerMode.getTimelineMode(): Timeline.Mode? {
    return when (this) {
        is MediaViewerEntryPoint.MediaViewerMode.TimelineImagesAndVideos -> timelineMode
        is MediaViewerEntryPoint.MediaViewerMode.TimelineFilesAndAudios -> timelineMode
        MediaViewerEntryPoint.MediaViewerMode.EventGallery -> null
    }
}
