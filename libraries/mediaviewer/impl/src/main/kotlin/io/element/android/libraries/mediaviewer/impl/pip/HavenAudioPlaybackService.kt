/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.mediaviewer.impl.pip

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import timber.log.Timber

/**
 * Haven: plays an audio file in the background, like a music app: with a media notification and lock screen controls,
 * while the app (or any other) is used. Started by [HavenBackgroundAudio].
 */
@OptIn(UnstableApi::class)
class HavenAudioPlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        // Like the media viewer's audio player, with MIDI too
        val renderersFactory = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        val player = ExoPlayer.Builder(this, renderersFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                // Pauses for calls and other apps' audio
                true,
            )
            // Pauses when headphones are unplugged
            .setHandleAudioBecomingNoisy(true)
            .build()
        val builder = MediaSession.Builder(this, player)
        // Tapping the notification opens the app
        packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            builder.setSessionActivity(PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        session = builder.build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the app away keeps it playing; once paused or done, the service goes too
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        HavenBackgroundAudio.onStopped()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}

/** Haven: hands audio files over to [HavenAudioPlaybackService]. */
object HavenBackgroundAudio {
    private var controller: ListenableFuture<MediaController>? = null

    // Lets go of what's playing (its file), once it's replaced or the player stops
    private var release: (() -> Unit)? = null

    /**
     * Plays [uri] in the background from [positionMs], in place of anything playing there already; [release] lets go of
     * its file once it's no longer played.
     */
    fun play(context: Context, uri: Uri, title: String, artist: String?, positionMs: Long, release: () -> Unit) {
        this.release?.invoke()
        this.release = release
        val appContext = context.applicationContext
        val item = MediaItem.Builder()
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .build()
            )
            .build()
        val future = controller?.takeIf { !it.isDone || runCatching { it.get().isConnected }.getOrDefault(false) }
            ?: MediaController.Builder(appContext, SessionToken(appContext, ComponentName(appContext, HavenAudioPlaybackService::class.java)))
                .setListener(object : MediaController.Listener {
                    override fun onDisconnected(controller: MediaController) {
                        this@HavenBackgroundAudio.controller = null
                    }
                })
                .buildAsync()
                .also { controller = it }
        playOn(future, item, positionMs, appContext)
    }

    internal fun onStopped() {
        release?.invoke()
        release = null
    }

    private fun playOn(future: ListenableFuture<MediaController>, item: MediaItem, positionMs: Long, appContext: Context) {
        future.addListener(
            {
                val mediaController = runCatching { future.get() }
                    .onFailure { Timber.w(it, "Couldn't connect to the background audio player") }
                    .getOrNull() ?: return@addListener
                mediaController.setMediaItem(item, positionMs)
                mediaController.prepare()
                mediaController.play()
            },
            ContextCompat.getMainExecutor(appContext),
        )
    }
}
