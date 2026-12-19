/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.mediaviewer.impl.pip

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.media3.exoplayer.ExoPlayer
import timber.log.Timber

/**
 * Haven: the Picture-in-Picture window's player, still playing, handed to the media viewer by its Fullscreen button,
 * so the video carries on without stopping and loading again. Main thread only.
 *
 * If no viewer takes it in time (the room didn't open, say), it's stopped and let go of.
 */
object HavenPipPlayerHandoff {
    class Handoff(
        val player: ExoPlayer,
        /** Lets go of the video's file or stream: to be called once the player is released. */
        val release: () -> Unit,
    )

    private const val TIMEOUT_MS = 10_000L

    private val handler = Handler(Looper.getMainLooper())
    private var waiting: Pair<String, Handoff>? = null
    private val expire = Runnable {
        waiting?.let { (_, handoff) ->
            Timber.d("No viewer took the Picture-in-Picture player")
            discard(handoff)
        }
        waiting = null
    }

    /** Offers [handoff], the player of the video with media source [mediaSourceUrl], to the next viewer that opens it. */
    @MainThread
    fun offer(mediaSourceUrl: String, handoff: Handoff) {
        handler.removeCallbacks(expire)
        waiting?.let { (_, old) -> discard(old) }
        waiting = mediaSourceUrl to handoff
        handler.postDelayed(expire, TIMEOUT_MS)
    }

    /** Takes the player waiting for the video with media source [mediaSourceUrl], if any; the taker releases it. */
    @MainThread
    fun take(mediaSourceUrl: String): Handoff? {
        val (url, handoff) = waiting ?: return null
        if (url != mediaSourceUrl) return null
        handler.removeCallbacks(expire)
        waiting = null
        return handoff
    }

    private fun discard(handoff: Handoff) {
        runCatching { handoff.player.release() }
        handoff.release()
    }
}

/**
 * Haven: the other way round, the media viewer's video players, which Picture-in-Picture takes as they are, still playing,
 * so the video carries on without stopping and loading again. Main thread only.
 */
object HavenViewerVideoPlayers {
    /** Takes the player away from the viewer (which then no longer pauses or releases it), or null if it can't go. */
    fun interface Taker {
        fun take(): HavenPipPlayerHandoff.Handoff?
    }

    private val takers = mutableMapOf<Uri, Taker>()

    /** [taker] gives the viewer's player of the video at [uri] away, until [unregister]ed. */
    @MainThread
    fun register(uri: Uri, taker: Taker) {
        takers[uri] = taker
    }

    @MainThread
    fun unregister(uri: Uri, taker: Taker) {
        if (takers[uri] === taker) takers.remove(uri)
    }

    /** Takes the viewer's player of the video at [uri], if there's one that can go; the taker releases it. */
    @MainThread
    fun take(uri: Uri): HavenPipPlayerHandoff.Handoff? = takers[uri]?.take()?.also { takers.remove(uri) }
}
