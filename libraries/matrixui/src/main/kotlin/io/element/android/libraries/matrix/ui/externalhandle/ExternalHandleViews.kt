/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.ui.externalhandle

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.libraries.designsystem.components.dialogs.ConfirmationDialog
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.matrix.api.media.MediaSource
import io.element.android.libraries.matrix.ui.R
import io.element.android.libraries.matrixmedia.api.MediaRequestData

private val ICON_SIZE = 16.dp
private const val ICON_THUMBNAIL_SIZE = 32L

/**
 * Haven: the network's icon for [handle]: Haven's own logo for a network it knows, else the one the profile gives; nothing
 * when there's neither. With [linked] and a link, tapping it opens their profile on that network, after asking (the
 * question also names the handle, unless [handleShown] says it's already beside the icon).
 */
@Composable
fun ExternalHandleIcon(
    handle: ExternalHandle?,
    modifier: Modifier = Modifier,
    linked: Boolean = false,
    handleShown: Boolean = false,
    size: Dp = ICON_SIZE,
) {
    if (handle == null || (handle.builtInIcon == null && handle.iconMxc == null)) return
    var confirming by remember { mutableStateOf(false) }
    val url = handle.url?.takeIf { linked }
    val description = stringResource(R.string.haven_external_handle_on, handle.handle, handle.platformName ?: handle.platform)
    NetworkIcon(
        handle = handle,
        description = description,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(3.dp))
            .then(if (url != null) Modifier.clickable(role = Role.Button) { confirming = true } else Modifier),
    )
    if (confirming && url != null) {
        OpenExternalHandleDialog(url = url, handle = handle.handle.takeUnless { handleShown }, onDismiss = { confirming = false })
    }
}

/**
 * Haven: [handle] as a badge, for a profile's header and the user card: the handle, its network's icon and, when it
 * has one, a link to their profile on that network (opened after asking).
 */
@Composable
fun ExternalHandleBadge(handle: ExternalHandle, modifier: Modifier = Modifier) {
    var confirming by remember { mutableStateOf(false) }
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = handle.handle,
            style = ElementTheme.typography.fontBodySmMedium,
            color = ElementTheme.colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (handle.builtInIcon != null || handle.iconMxc != null) {
            Spacer(Modifier.width(6.dp))
            NetworkIcon(
                handle = handle,
                description = handle.platformName ?: handle.platform,
                modifier = Modifier.size(ICON_SIZE).clip(RoundedCornerShape(3.dp)),
            )
        }
        handle.url?.let { url ->
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = CompoundIcons.Link(),
                contentDescription = url,
                tint = ElementTheme.colors.iconSecondary,
                modifier = Modifier
                    .size(20.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .clickable(role = Role.Button) { confirming = true },
            )
            if (confirming) OpenExternalHandleDialog(url = url, handle = null, onDismiss = { confirming = false })
        }
    }
}

@Composable
private fun NetworkIcon(handle: ExternalHandle, description: String, modifier: Modifier) {
    val builtIn = handle.builtInIcon
    if (builtIn != null) {
        Image(painter = painterResource(builtIn), contentDescription = description, contentScale = ContentScale.Fit, modifier = modifier)
    } else if (handle.iconMxc != null) {
        AsyncImage(
            model = MediaRequestData(MediaSource(handle.iconMxc), MediaRequestData.Kind.Thumbnail(ICON_THUMBNAIL_SIZE)),
            contentDescription = description,
            contentScale = ContentScale.Fit,
            modifier = modifier,
        )
    }
}

/** Asks before opening [url], someone's profile on another network ([handle] there, when it isn't shown already). */
@Composable
private fun OpenExternalHandleDialog(url: String, handle: String?, onDismiss: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    ConfirmationDialog(
        title = stringResource(R.string.haven_external_handle_open_title),
        content = if (handle != null) {
            stringResource(R.string.haven_external_handle_open_message_with_handle, handle, url)
        } else {
            stringResource(R.string.haven_external_handle_open_message, url)
        },
        submitText = stringResource(R.string.haven_external_handle_open),
        onSubmitClick = {
            onDismiss()
            runCatching { uriHandler.openUri(url) }
        },
        onDismiss = onDismiss,
    )
}
