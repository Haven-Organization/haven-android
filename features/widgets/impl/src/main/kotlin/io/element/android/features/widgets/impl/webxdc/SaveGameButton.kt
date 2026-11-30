/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.widgets.impl.R
import io.element.android.libraries.designsystem.preview.ElementPreview
import io.element.android.libraries.designsystem.preview.PreviewsDayNight
import io.element.android.libraries.designsystem.theme.components.CircularProgressIndicator
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconButton

internal enum class SaveState { Idle, Saving, Saved, Failed }

private val BADGE_SIZE = 12.dp

/** How far the badge goes past the disk's corner. */
private val BADGE_OFFSET = 3.dp

/** The disk stops this far from the badge. */
private val BADGE_GAP = 1.5.dp

/** Saves the game: a floppy disk, with how that's going in its corner. */
@Composable
internal fun SaveGameButton(state: SaveState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val description = stringResource(
        when (state) {
            SaveState.Idle -> R.string.webxdc_save
            SaveState.Saving -> R.string.webxdc_saving
            SaveState.Saved -> R.string.webxdc_saved
            SaveState.Failed -> R.string.webxdc_save_failed
        }
    )
    IconButton(
        onClick = onClick,
        enabled = state != SaveState.Saving,
        modifier = modifier.semantics { contentDescription = description },
    ) {
        Box(Modifier.size(24.dp)) {
            Icon(
                painter = painterResource(R.drawable.ic_save_game),
                contentDescription = null,
                modifier = Modifier
                    .size(24.dp)
                    .then(if (state == SaveState.Idle) Modifier else Modifier.cutOutBadge()),
            )
            val badge = Modifier
                .align(Alignment.BottomEnd)
                .offset(BADGE_OFFSET, BADGE_OFFSET)
                .size(BADGE_SIZE)
            when (state) {
                SaveState.Idle -> Unit
                SaveState.Saving -> CircularProgressIndicator(
                    modifier = badge,
                    color = ElementTheme.colors.iconPrimary,
                    strokeWidth = 2.dp,
                )
                SaveState.Saved -> Icon(
                    imageVector = CompoundIcons.CheckCircleSolid(),
                    contentDescription = null,
                    tint = ElementTheme.colors.iconSuccessPrimary,
                    modifier = badge,
                )
                SaveState.Failed -> Icon(
                    imageVector = CompoundIcons.ErrorSolid(),
                    contentDescription = null,
                    tint = ElementTheme.colors.iconCriticalPrimary,
                    modifier = badge,
                )
            }
        }
    }
}

/** Clears the place of the badge, whatever the bar behind looks like. */
private fun Modifier.cutOutBadge() = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val center = size.width + BADGE_OFFSET.toPx() - BADGE_SIZE.toPx() / 2
        drawCircle(
            color = Color.Black,
            radius = BADGE_SIZE.toPx() / 2 + BADGE_GAP.toPx(),
            center = Offset(center, center),
            blendMode = BlendMode.Clear,
        )
    }

@PreviewsDayNight
@Composable
internal fun SaveGameButtonPreview() = ElementPreview {
    Row {
        SaveState.entries.forEach { SaveGameButton(state = it, onClick = {}) }
    }
}
