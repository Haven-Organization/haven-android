/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.mediaplayer.impl.background

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.suspendCancellableCoroutine
import timber.log.Timber
import kotlin.coroutines.resume

/**
 * Haven: the app's audio player, like a music app's: with a media notification and lock screen controls, and it keeps
 * playing while the app (or any other) is used. Post audio, voice messages and the media viewer's "play in the
 * background" all play here, through [HavenAudio], so one plays at a time.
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
            // Keeps playing with the screen off
            .setWakeMode(C.WAKE_MODE_LOCAL)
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
        HavenAudio.onStopped()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}

/**
 * Haven: the app's side of [HavenAudioPlaybackService]'s player. Used on the main thread.
 */
object HavenAudio {
    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private val listeners = mutableListOf<Player.Listener>()

    // Lets go of what's playing (its file), once it's replaced or the player stops
    private var release: (() -> Unit)? = null

    /** The player, if connected (so it may be playing something). */
    val player: Player?
        get() = controller?.takeIf { it.isConnected }

    /** Runs [block] with the player, connecting to it first if need be. */
    fun withPlayer(context: Context, block: (Player) -> Unit) {
        player?.let {
            block(it)
            return
        }
        val future = connect(context)
        future.addListener(
            {
                runCatching { future.get() }
                    .onFailure { Timber.w(it, "Couldn't connect to the background audio player") }
                    .getOrNull()
                    ?.let(block)
            },
            ContextCompat.getMainExecutor(context.applicationContext),
        )
    }

    /** The player, connecting to it first if need be; null if it couldn't. */
    suspend fun awaitPlayer(context: Context): Player? = player ?: suspendCancellableCoroutine { continuation ->
        withPlayer(context) { continuation.resume(it) }
        val future = future
        future?.addListener(
            { if (runCatching { future.get() }.isFailure && continuation.isActive) continuation.resume(null) },
            ContextCompat.getMainExecutor(context.applicationContext),
        )
    }

    /** Listens to the player, from now on and once connected. */
    fun addListener(listener: Player.Listener) {
        listeners += listener
        controller?.addListener(listener)
    }

    fun removeListener(listener: Player.Listener) {
        listeners -= listener
        controller?.removeListener(listener)
    }

    /**
     * Plays [item] from [positionMs], in place of anything playing already; [release] lets go of its file once it's no
     * longer played.
     */
    fun play(context: Context, item: MediaItem, positionMs: Long, release: (() -> Unit)?) {
        replaceRelease(release)
        withPlayer(context) { player ->
            player.setMediaItem(item, positionMs)
            player.prepare()
            player.play()
        }
    }

    /** What's played is about to be replaced by something which [release] lets go of. */
    fun replaceRelease(release: (() -> Unit)?) {
        val old = this.release
        this.release = release
        old?.invoke()
    }

    internal fun onStopped() {
        release?.invoke()
        release = null
    }

    private fun connect(context: Context): ListenableFuture<MediaController> {
        future?.takeIf { !it.isDone }?.let { return it }
        val appContext = context.applicationContext
        val future = MediaController.Builder(appContext, SessionToken(appContext, ComponentName(appContext, HavenAudioPlaybackService::class.java)))
            .setApplicationLooper(Looper.getMainLooper())
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) {
                    if (this@HavenAudio.controller === controller) {
                        this@HavenAudio.controller = null
                        this@HavenAudio.future = null
                    }
                }
            })
            .buildAsync()
        this.future = future
        future.addListener(
            {
                val connected = runCatching { future.get() }.getOrNull() ?: return@addListener
                controller = connected
                listeners.forEach(connected::addListener)
            },
            ContextCompat.getMainExecutor(appContext),
        )
        return future
    }
}

/** Haven: hands audio files over to [HavenAudioPlaybackService]. */
object HavenBackgroundAudio {
    /**
     * Plays [uri] in the background from [positionMs], in place of anything playing there already; [release] lets go of
     * its file once it's no longer played.
     */
    fun play(context: Context, uri: Uri, title: String, artist: String?, positionMs: Long, release: () -> Unit) {
        val item = MediaItem.Builder()
            .setUri(uri)
            .setMediaId(uri.toString())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .build()
            )
            .build()
        HavenAudio.play(context, item, positionMs, release)
    }
}
