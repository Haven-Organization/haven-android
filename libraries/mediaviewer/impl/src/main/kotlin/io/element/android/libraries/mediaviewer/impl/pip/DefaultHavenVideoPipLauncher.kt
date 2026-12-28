/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.mediaviewer.impl.pip

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import chat.schildi.lib.preferences.ScPreferencesStore
import chat.schildi.lib.preferences.ScPrefs
import dev.zacsweers.metro.ContributesBinding
import io.element.android.libraries.core.mimetype.MimeTypes.isMimeTypeVideo
import io.element.android.libraries.deeplink.api.DeepLinkCreator
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.AppCoroutineScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.media.MatrixMediaLoader
import io.element.android.libraries.matrix.api.media.MediaFile
import io.element.android.libraries.matrix.api.media.toFile
import io.element.android.libraries.mediaviewer.api.HavenVideoPip
import io.element.android.libraries.mediaviewer.api.HavenVideoPipLauncher
import io.element.android.libraries.mediaviewer.impl.local.player.HavenVideoStreams
import io.element.android.libraries.mediaviewer.impl.viewer.isEncrypted
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import timber.log.Timber

// Haven: session-wide, for Social pages too (they open videos outside any room screen)
@ContributesBinding(SessionScope::class)
class DefaultHavenVideoPipLauncher(
    @ApplicationContext private val context: Context,
    @AppCoroutineScope private val appCoroutineScope: CoroutineScope,
    private val matrixClient: MatrixClient,
    private val mediaLoader: MatrixMediaLoader,
    private val deepLinkCreator: DeepLinkCreator,
    private val preferencesStore: ScPreferencesStore,
) : HavenVideoPipLauncher {
    override fun playIfAutomatic(video: HavenVideoPip.Video, aspectRatio: Float?): Boolean {
        if (!preferencesStore.getCachedOrDefaultValue(ScPrefs.HAVEN_VIDEO_AUTO_PIP)) return false
        if (!video.mediaInfo.mimeType.isMimeTypeVideo()) return false
        if (!HavenVideoPipActivity.isAllowed(context)) return false
        play(video, aspectRatio, positionMs = null, allowStreaming = true)
        return true
    }

    /** Opens the window straight away; the video plays in it once it's streaming, or downloaded. */
    private fun play(video: HavenVideoPip.Video, aspectRatio: Float?, positionMs: Long?, allowStreaming: Boolean) {
        val media = CompletableDeferred<Uri>()
        var mediaFile: MediaFile? = null
        var endStream: (() -> Unit)? = null
        val job = appCoroutineScope.launch {
            runCatching {
                val stream = if (allowStreaming) stream(video, aspectRatio) else null
                endStream = stream?.second
                stream?.first ?: mediaLoader.downloadMediaFile(
                    source = video.mediaSource,
                    mimeType = video.mediaInfo.mimeType,
                    filename = video.mediaInfo.filename,
                ).getOrThrow().also { mediaFile = it }.toFile().toUri()
            }
                .onSuccess { media.complete(it) }
                .onFailure {
                    Timber.w(it, "Couldn't load ${video.eventId} for Picture-in-Picture")
                    media.completeExceptionally(it)
                }
        }
        HavenVideoPipActivity.start(
            context,
            HavenVideoPipActivity.Session(
                video = video,
                media = media,
                positionMs = positionMs,
                aspectRatio = aspectRatio,
                openRoom = HavenVideoPipActivity.openRoomIntent(context, deepLinkCreator, video.sessionId, video.roomId),
                release = {
                    job.cancel()
                    mediaFile?.close()
                    endStream?.invoke()
                },
            ),
        )
    }

    /** An unencrypted video plays straight from the homeserver, see [HavenVideoStreams]: its URL, and what ends the stream; null when it can't. */
    private suspend fun stream(video: HavenVideoPip.Video, aspectRatio: Float?): Pair<Uri, () -> Unit>? {
        if (video.mediaSource.isEncrypted()) return null
        val credentials = matrixClient.havenRawCredentials().getOrNull() ?: return null
        val uri = HavenVideoStreams.urlFor(credentials, video.mediaSource.safeUrl) ?: return null
        val endStream = HavenVideoStreams.register(uri, credentials.accessToken) {
            // The server couldn't stream it: download it whole, in the same window, and carry on from where it got to
            Timber.d("Streaming failed for ${video.eventId}, downloading it instead")
            play(video, aspectRatio, positionMs = HavenPlaybackPositions[uri], allowStreaming = false)
        }
        return uri to endStream
    }
}
