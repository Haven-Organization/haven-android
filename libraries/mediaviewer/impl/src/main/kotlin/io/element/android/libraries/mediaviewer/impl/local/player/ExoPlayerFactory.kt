/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2024, 2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.mediaviewer.impl.local.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory

@OptIn(UnstableApi::class)
@Composable
fun rememberExoPlayer(forAudioOnly: Boolean): ExoPlayer {
    return if (LocalInspectionMode.current) {
        remember {
            ExoPlayerForPreview()
        }
    } else {
        val context = LocalContext.current
        remember {
            if (forAudioOnly) {
                // Required for media3-exoplayer-midi to decode MIDI samples produced by DefaultExtractorsFactory.
                val renderersFactory = DefaultRenderersFactory(context)
                    .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                ExoPlayer.Builder(context, renderersFactory).build()
            } else {
                // Haven: the app's context, as the player can go on to Picture-in-Picture (see HavenViewerVideoPlayers)
                buildVideoExoPlayer(context.applicationContext)
            }
        }
    }
}

/** Haven: a player for videos, including those streamed from the homeserver (see [HavenVideoStreams]). */
@OptIn(UnstableApi::class)
internal fun buildVideoExoPlayer(context: Context): ExoPlayer {
    val dataSourceFactory = DefaultDataSource.Factory(context, HavenVideoStreams.dataSourceFactory(context))
    return ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
        .build()
}
