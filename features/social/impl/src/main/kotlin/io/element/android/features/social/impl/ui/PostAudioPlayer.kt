/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.social.impl.data.SocialAudioPlayer
import io.element.android.features.social.impl.msc.PostMedia
import io.element.android.libraries.designsystem.theme.components.CircularProgressIndicator
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.Slider
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.matrix.api.media.MediaSource

/** Haven: a post's audio file, played in the post: play/pause, where it's up to (drag to move), its length and name. */
@Composable
fun PostAudioPlayer(media: PostMedia, player: SocialAudioPlayer, modifier: Modifier = Modifier) {
    val url = media.url ?: return
    val key = url
    val playing by player.state.collectAsState()
    val state = playing?.takeIf { it.key == key }
    val durationMs = state?.durationMs ?: media.durationMs
    // While dragging: where the thumb is, rather than where the audio is
    var dragFraction by remember(key) { mutableStateOf<Float?>(null) }
    val fraction = dragFraction ?: if (durationMs != null && durationMs > 0 && state != null) {
        (state.positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
    } else {
        0f
    }
    val shape = RoundedCornerShape(12.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .padding(top = 8.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(ElementTheme.colors.bgSubtleSecondary)
            .border(1.dp, ElementTheme.colors.borderInteractiveSecondary, shape)
            .padding(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(ElementTheme.colors.bgCanvasDefault)
                .clickable {
                    player.toggle(key, MediaSource(url, media.encryptedFileJson), media.mimetype, media.filename, media.durationMs)
                },
        ) {
            when {
                state?.isLoading == true && !state.isPlaying -> CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                state?.failed == true -> Icon(CompoundIcons.Restart(), contentDescription = null, tint = ElementTheme.colors.iconCriticalPrimary)
                state?.isPlaying == true -> Icon(CompoundIcons.PauseSolid(), contentDescription = null, tint = ElementTheme.colors.iconPrimary)
                else -> Icon(CompoundIcons.PlaySolid(), contentDescription = null, tint = ElementTheme.colors.iconPrimary)
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = media.filename.orEmpty(),
                    style = ElementTheme.typography.fontBodySmMedium,
                    color = ElementTheme.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = buildString {
                        if (state != null) append(formatDuration(dragFraction?.let { f -> durationMs?.let { (it * f).toLong() } } ?: state.positionMs)).append(" / ")
                        append(durationMs?.let(::formatDuration) ?: "--:--")
                    },
                    style = ElementTheme.typography.fontBodySmRegular,
                    color = ElementTheme.colors.textSecondary,
                )
            }
            Slider(
                value = fraction,
                onValueChange = { dragFraction = it },
                onValueChangeFinish = {
                    dragFraction?.let { player.seek(key, it) }
                    dragFraction = null
                },
                enabled = state != null && !state.failed && state.durationMs != null,
            )
        }
    }
}
