/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.messages.impl.timeline.components.event.webxdc

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.messages.impl.timeline.di.LocalTimelineItemPresenterFactories
import io.element.android.features.messages.impl.timeline.di.rememberPresenter
import io.element.android.features.messages.impl.timeline.model.event.TimelineItemFileContent
import io.element.android.features.social.api.HavenAppPromptsHost
import io.element.android.features.social.api.HavenAppRemovalDialogs
import io.element.android.features.widgets.api.R
import io.element.android.features.widgets.api.WebxdcCartridge
import io.element.android.libraries.architecture.Presenter
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.ButtonSize
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconSource
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.ui.common.layout.ContentAvoidingLayoutData

/** Haven: opens a game's file in the media viewer (to save or share it), where the timeline can. */
val LocalWebxdcOpenAsFile = staticCompositionLocalOf<((EventId) -> Unit)?> { null }

/**
 * Haven: a webxdc game (or a Flash one, in a build with Ruffle) in the timeline, as Haven Desktop shows it: the game as
 * a cartridge (tap it to play), then its name, "webxdc game" or "Flash game", and Play, Add to Apps and Download.
 */
@Composable
fun WebxdcCartridgeView(
    content: TimelineItemFileContent,
    eventId: EventId?,
    hideMediaContent: Boolean,
    onPlay: (() -> Unit)?,
    onLongClick: () -> Unit,
    onContentLayoutChange: (ContentAvoidingLayoutData) -> Unit,
    modifier: Modifier = Modifier,
) {
    val presenter: Presenter<WebxdcCartridgeState> = LocalTimelineItemPresenterFactories.current.rememberPresenter(content)
    val state = presenter.present()
    // Like Desktop: the game is read for its name and icon only when media shows here.
    LaunchedEffect(hideMediaContent) {
        if (!hideMediaContent) state.eventSink(WebxdcCartridgeEvent.LoadCover)
    }
    LaunchedEffect(Unit) {
        // The buttons are where the timestamp would go: it goes under them.
        onContentLayoutChange(ContentAvoidingLayoutData.NotOverlapping)
    }
    HavenAppRemovalDialogs(state.removal)
    HavenAppPromptsHost(state.prompts)
    val openAsFile = LocalWebxdcOpenAsFile.current
    // Not for a message that hasn't been sent yet: it has no id to link to.
    val sentEventId = eventId?.takeIf { it.value.startsWith("$") }
    val playLabel = stringResource(R.string.webxdc_play_game, state.name)
    Column(
        modifier = modifier
            .widthIn(max = 360.dp)
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        WebxdcCartridge(
            colorSeed = content.mediaSource.safeUrl,
            icon = state.cover?.image?.takeUnless { hideMediaContent },
            title = state.name,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .width(CARTRIDGE_WIDTH)
                .then(
                    if (onPlay != null) {
                        Modifier.combinedClickable(onClickLabel = playLabel, role = Role.Button, onClick = onPlay, onLongClick = onLongClick)
                    } else {
                        Modifier
                    }
                ),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "🎮 " + state.name,
                    style = ElementTheme.typography.fontBodyMdMedium,
                    color = ElementTheme.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(if (state.flash) R.string.webxdc_kind_flash else R.string.webxdc_kind),
                    style = ElementTheme.typography.fontBodySmRegular,
                    color = ElementTheme.colors.textSecondary,
                    maxLines = 1,
                )
            }
            if (onPlay != null) {
                Button(
                    text = stringResource(R.string.webxdc_play),
                    onClick = onPlay,
                    size = ButtonSize.Small,
                    leadingIcon = IconSource.Vector(CompoundIcons.PlaySolid()),
                )
            }
            if (sentEventId != null && state.appsEnabled) {
                val added = state.appFor(sentEventId)
                RoundIconButton(
                    icon = CompoundIcons.Grid(),
                    contentDescription = stringResource(if (added != null) R.string.webxdc_remove_from_apps else R.string.webxdc_add_to_apps),
                    filled = added != null,
                    enabled = !state.changingApps && added?.bundled != true,
                    onClick = { state.eventSink(WebxdcCartridgeEvent.ToggleApp(sentEventId)) },
                )
            }
            if (sentEventId != null && openAsFile != null) {
                RoundIconButton(
                    icon = CompoundIcons.Download(),
                    contentDescription = stringResource(R.string.webxdc_download),
                    filled = false,
                    enabled = true,
                    onClick = { openAsFile(sentEventId) },
                )
            }
        }
    }
}

/** Desktop's icon-only buttons: round, outlined, or filled when on (as Add to Apps is for a game in Apps). */
@Composable
private fun RoundIconButton(
    icon: ImageVector,
    contentDescription: String,
    filled: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = ElementTheme.colors
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .then(
                if (filled) {
                    Modifier.background(colors.bgActionPrimaryRest)
                } else {
                    Modifier.border(1.dp, colors.borderInteractiveSecondary, CircleShape)
                }
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.5f),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (filled) colors.iconOnSolidPrimary else colors.iconPrimary,
            modifier = Modifier.size(20.dp),
        )
    }
}

private val CARTRIDGE_WIDTH = 140.dp
