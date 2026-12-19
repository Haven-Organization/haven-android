/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.mediaviewer.impl.pip

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.util.Rational
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ProgressBar
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import io.element.android.libraries.deeplink.api.DeepLinkCreator
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.mediaviewer.api.HavenVideoPip
import io.element.android.libraries.mediaviewer.impl.local.player.HavenVideoStreams
import io.element.android.libraries.mediaviewer.impl.local.player.buildVideoExoPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import timber.log.Timber
import java.lang.ref.WeakReference

/**
 * Haven: plays a video in Android's Picture-in-Picture window, the one Element Call uses too. It starts in a corner,
 * can be dragged around and pinched to resize, and dragging it onto the ⊗ at the bottom of the screen closes it and stops
 * the video. It closes by itself when the video ends. Its Fullscreen button opens the video back up in the media viewer, where it was up to.
 *
 * It's its own task, so the rest of the app (and other apps) can be used while it plays.
 */
@RequiresApi(Build.VERSION_CODES.O)
open class HavenVideoPipActivity : ComponentActivity() {
    /**
     * The same window under another name. Android opens a Picture-in-Picture window where the last one of the same name was,
     * even one dragged onto the ⊗ to close it: after that, the next window takes the other name, so it starts in Android's
     * default corner instead.
     */
    class Fresh : HavenVideoPipActivity()

    /** What to play, handed over in memory: a video's stream URL is only usable with the token kept in this process. */
    data class Session(
        val video: HavenVideoPip.Video,
        /** The video's file or stream, once it's downloaded (or ready to stream); the window waits for it. */
        val media: Deferred<Uri>,
        /** Where to start, else where it was last up to. */
        val positionMs: Long?,
        /** The window's shape (width / height) until the video starts, if known. */
        val aspectRatio: Float?,
        /** Opens the video's room in the app, for Fullscreen. */
        val openRoom: Intent,
        /** Lets go of the video's file or stream, once it's no longer played. */
        val release: () -> Unit,
        /** The viewer's player, already playing [media] (see [HavenViewerVideoPlayers]): the window carries on with it. */
        val player: ExoPlayer? = null,
    )

    private lateinit var player: ExoPlayer
    private lateinit var playerView: PlayerView
    private lateinit var loading: ProgressBar
    private lateinit var content: View
    private var loadJob: Job? = null
    private var session: Session? = null
    private var aspectRatio: Rational? = null
    private var openingFullscreen = false

    /** The player went to the viewer with the video (see [HavenPipPlayerHandoff]): it's no longer this window's to release. */
    private var handedOff = false

    private val listener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                aspectRatio = pipAspectRatio(videoSize.width, videoSize.height)
                updatePipParams()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePipParams()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // Done playing: the window closes
            if (playbackState == Player.STATE_ENDED && !openingFullscreen) finishAndRemoveTask()
        }

        override fun onRenderedFirstFrame() {
            loading.visibility = View.GONE
        }

        override fun onPlayerError(error: PlaybackException) {
            Timber.w(error, "Picture-in-Picture player error")
            val uri = player.currentMediaItem?.localConfiguration?.uri?.takeIf { HavenVideoStreams.isStream(it) }
            // The ERROR_CODE_IO_* codes are 2xxx: the server couldn't stream it, it's downloaded whole instead
            if (uri != null && error.errorCode / 1000 == PlaybackException.ERROR_CODE_IO_UNSPECIFIED / 1000) {
                HavenPlaybackPositions[uri] = player.currentPosition
                HavenVideoStreams.onPlaybackFailed(uri)
            }
        }
    }

    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_TOGGLE_PLAY) {
                if (handedOff) return
                if (player.isPlaying) player.pause() else player.play()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app's context, not this window's: the player can outlive it, handed to the viewer
        player = pending?.player ?: buildVideoExoPlayer(applicationContext)
        player.addListener(listener)
        playerView = PlayerView(this).apply {
            player = this@HavenVideoPipActivity.player
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShutterBackgroundColor(Color.BLACK)
        }
        loading = ProgressBar(this).apply { isIndeterminate = true }
        content = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(playerView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(loading, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
            // Android opens the window full screen for a moment, even straight into Picture-in-Picture: it's see-through until
            // it's in its corner, so what's behind it doesn't flash
            if (!isInPictureInPictureMode) {
                visibility = View.INVISIBLE
                postDelayed({ visibility = View.VISIBLE }, SHOW_ANYWAY_MS)
            }
        }
        setContentView(content)
        ContextCompat.registerReceiver(this, actionReceiver, IntentFilter(ACTION_TOGGLE_PLAY), ContextCompat.RECEIVER_NOT_EXPORTED)
        open = WeakReference(this)
        if (!play()) finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Another video sent to Picture-in-Picture: it takes the window's place
        play()
    }

    /** Plays the session waiting to start, in Picture-in-Picture; false when there's none. */
    private fun play(): Boolean {
        val next = pending ?: return false
        pending = null
        loadJob?.cancel()
        val adopted = next.player
        if (adopted == null) {
            player.stop()
            player.clearMediaItems()
        } else if (adopted !== player) {
            // The viewer's player, still playing, takes the place of this window's
            player.removeListener(listener)
            player.release()
            player = adopted
            player.addListener(listener)
            playerView.player = adopted
        }
        session?.release?.invoke()
        session = next
        // Its shape until the video starts, then the video's (onVideoSizeChanged)
        aspectRatio = adopted?.videoSize?.takeIf { it.width > 0 && it.height > 0 }?.let { pipAspectRatio(it.width, it.height) }
            ?: next.aspectRatio?.let { pipAspectRatio(it) }
        updatePipParams()
        if (adopted != null) {
            // Already playing, from where it was up to: nothing to load
            loading.visibility = if (adopted.playbackState == Player.STATE_READY) View.GONE else View.VISIBLE
            adopted.play()
        } else {
            loading.visibility = View.VISIBLE
            loadJob = lifecycleScope.launch {
                val uri = try {
                    next.media.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(e, "Couldn't load the video for Picture-in-Picture")
                    // The viewer shows the error, and can try again
                    openFullscreen()
                    return@launch
                }
                player.setMediaItem(MediaItem.fromUri(uri), next.positionMs ?: HavenPlaybackPositions[uri])
                player.prepare()
                player.play()
            }
        }
        // Started straight into Picture-in-Picture (see start), unless the system couldn't
        if (!isInPictureInPictureMode) {
            val entered = runCatching { enterPictureInPictureMode(pipParams()) }
                .onFailure { Timber.w(it, "Couldn't enter Picture-in-Picture") }
                .getOrDefault(false)
            // Picture-in-Picture turned off for the app in Android's settings: back to the viewer instead
            if (!entered) openFullscreen()
        }
        return true
    }

    private fun pipParams(): PictureInPictureParams {
        val playing = player.isPlaying || player.playWhenReady
        val toggle = RemoteAction(
            Icon.createWithResource(this, if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play),
            getString(if (playing) PAUSE_LABEL else PLAY_LABEL),
            getString(if (playing) PAUSE_LABEL else PLAY_LABEL),
            PendingIntent.getBroadcast(
                this,
                0,
                Intent(ACTION_TOGGLE_PLAY).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        return PictureInPictureParams.Builder()
            .apply { aspectRatio?.let(::setAspectRatio) }
            .setActions(listOf(toggle))
            .build()
    }

    private fun updatePipParams() {
        if (isFinishing || isDestroyed) return
        runCatching { setPictureInPictureParams(pipParams()) }
            .onFailure { Timber.w(it, "Couldn't update Picture-in-Picture") }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) content.visibility = View.VISIBLE
        // Already closing (the video ended, say): not its Fullscreen button
        if (isInPictureInPictureMode || isFinishing) return
        if (lifecycle.currentState == Lifecycle.State.CREATED) {
            // Closed: dragged onto the ⊗, or its close button. The next window isn't to open down there.
            useFresh = this !is Fresh
            player.stop()
            finishAndRemoveTask()
        } else {
            // Its Fullscreen button
            openFullscreen()
        }
    }

    /** Opens the video back up in the media viewer, where it was up to, and closes this window. */
    private fun openFullscreen() {
        if (openingFullscreen) return
        openingFullscreen = true
        val current = session
        if (current != null) {
            HavenVideoPip.requestReopen(current.video, player.currentPosition.coerceAtLeast(0))
            if (player.currentMediaItem != null && player.playbackState != Player.STATE_ENDED) {
                // The player itself goes to the viewer, still playing, so the video doesn't stop and load again
                player.removeListener(listener)
                HavenPipPlayerHandoff.offer(current.video.mediaSource.safeUrl, HavenPipPlayerHandoff.Handoff(player, current.release))
                handedOff = true
                session = null
            } else {
                player.stop()
            }
            showInApp(applicationContext, current)
        }
        finishAndRemoveTask()
    }

    /** Whether the window is there to play another video in. */
    private fun canPlayAnother() = !isFinishing && !isDestroyed && !openingFullscreen && isInPictureInPictureMode

    override fun onDestroy() {
        if (open?.get() === this) open = null
        loadJob?.cancel()
        unregisterReceiver(actionReceiver)
        if (!handedOff) player.release()
        session?.release?.invoke()
        session = null
        super.onDestroy()
    }

    companion object {
        private const val ACTION_TOGGLE_PLAY = "io.element.android.libraries.mediaviewer.pip.TOGGLE_PLAY"
        private val PLAY_LABEL = io.element.android.libraries.ui.strings.R.string.a11y_play
        private val PAUSE_LABEL = io.element.android.libraries.ui.strings.R.string.a11y_pause

        // Android's limits for a Picture-in-Picture window's shape
        private const val MAX_ASPECT = 2.39

        // In case Android doesn't say the window is in Picture-in-Picture
        private const val SHOW_ANYWAY_MS = 1000L

        @Volatile
        private var pending: Session? = null

        /** Whether the next window opens as [Fresh], see there. */
        private var useFresh = false

        /** The window that's open, if any. */
        private var open: WeakReference<HavenVideoPipActivity>? = null

        private val mainHandler = Handler(Looper.getMainLooper())

        // How long the room has to open the video by itself, once the app is back in front, see showInApp
        private const val ROOM_TAKES_VIDEO_MS = 700L

        /** Whether this device can show videos in Picture-in-Picture. */
        fun isSupported(context: Context): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

        /** Whether Picture-in-Picture is turned on for the app (Android's per-app switch, on unless turned off). */
        fun isAllowed(context: Context): Boolean {
            if (!isSupported(context)) return false
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return true
            val mode = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, Process.myUid(), context.packageName)
                } else {
                    @Suppress("DEPRECATION")
                    appOps.checkOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, Process.myUid(), context.packageName)
                }
            }.getOrDefault(AppOpsManager.MODE_ALLOWED)
            return mode == AppOpsManager.MODE_ALLOWED
        }

        /** Opens Android's Picture-in-Picture switch for the app (else the app's settings page), to turn it on. */
        fun openSettings(context: Context) {
            val packageUri = Uri.fromParts("package", context.packageName, null)
            val pipSettings = Intent(ACTION_PIP_SETTINGS, packageUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val appSettings = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(pipSettings) }
                .recoverCatching { context.startActivity(appSettings) }
                .onFailure { Timber.w(it, "Couldn't open the Picture-in-Picture settings") }
        }

        // Settings.ACTION_PICTURE_IN_PICTURE_SETTINGS, which isn't public: with the app's package, its own switch
        private const val ACTION_PIP_SETTINGS = "android.settings.PICTURE_IN_PICTURE_SETTINGS"

        /**
         * Plays [session] in Picture-in-Picture (in place of any video already there). On Android 13 and later the window
         * opens straight in Picture-in-Picture, without showing full screen first.
         */
        fun start(context: Context, session: Session) {
            // One that never got to play
            pending?.let {
                it.player?.release()
                it.release()
            }
            pending = session
            if (open?.get()?.canPlayAnother() != true) {
                launch(context, session)
                return
            }
            // Handed straight to the open window: launching it again would make Android take it out of Picture-in-Picture.
            // Posted, as this can be called from its own player's error listener.
            mainHandler.post {
                if (pending !== session) return@post
                val window = open?.get()?.takeIf { it.canPlayAnother() }
                if (window != null) window.play() else launch(context, session)
            }
        }

        @SuppressLint("NewApi")
        private fun launch(context: Context, session: Session) {
            val window = if (useFresh) Fresh::class.java else HavenVideoPipActivity::class.java
            val intent = Intent(context, window).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val params = PictureInPictureParams.Builder()
                    .apply { session.aspectRatio?.let { setAspectRatio(pipAspectRatio(it)) } }
                    .build()
                val launched = runCatching { context.startActivity(intent, ActivityOptions.makeLaunchIntoPip(params).toBundle()) }
                    .onFailure { Timber.w(it, "Couldn't launch straight into Picture-in-Picture") }
                    .isSuccess
                if (launched) return
            }
            context.startActivity(intent)
        }

        /**
         * Brings the app to the front for the video waiting in [HavenVideoPip]. When its room is what the app shows, the
         * room opens the viewer itself and keeps its place in the timeline; otherwise the room is opened first. (Opening it
         * always would replace the room that's showing, with the viewer it just opened.)
         */
        private fun showInApp(context: Context, session: Session) {
            val app = context.packageManager.getLaunchIntentForPackage(context.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(app ?: session.openRoom) }
                .onFailure { Timber.w(it, "Couldn't open the app for the video") }
            mainHandler.postDelayed(
                {
                    if (HavenVideoPip.reopenRequests.value === session.video) {
                        runCatching { context.startActivity(session.openRoom) }
                            .onFailure { Timber.w(it, "Couldn't open the room for the video") }
                    }
                },
                ROOM_TAKES_VIDEO_MS,
            )
        }

        /** Opens [roomId] of [sessionId] in the app, for the window's Fullscreen button. */
        fun openRoomIntent(context: Context, deepLinkCreator: DeepLinkCreator, sessionId: SessionId, roomId: RoomId): Intent =
            (context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent())
                .setPackage(context.packageName)
                .setAction(Intent.ACTION_VIEW)
                .setData(deepLinkCreator.create(sessionId, roomId, null, null).toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        private fun pipAspectRatio(width: Int, height: Int): Rational = pipAspectRatio(width.toFloat() / height)

        private fun pipAspectRatio(ratio: Float): Rational = when {
            ratio > MAX_ASPECT -> Rational(239, 100)
            ratio < 1 / MAX_ASPECT -> Rational(100, 239)
            else -> Rational((ratio * 1000).toInt().coerceAtLeast(1), 1000)
        }
    }
}
