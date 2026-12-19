/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.features.social.api.HavenAppItem
import io.element.android.features.social.api.widgetOrigin
import io.element.android.features.widgets.impl.R
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.components.preferences.PreferenceCategory
import io.element.android.libraries.designsystem.theme.components.ButtonSize
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.OutlinedButton
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton

/**
 * Haven: a widget app's Permissions in Settings > Apps, like Haven Desktop's: the answers the user told it to remember on this
 * device, by the place it runs in, then its microphone, each with Ask again. Always shown, saying so when there are none.
 */
@Composable
internal fun AppPermissionsSettings(item: HavenAppItem.Widget, memory: AppPermissionMemory, widgets: WidgetManager) {
    val changes by memory.changes.collectAsState()
    val places = remember(changes, item.id) { memory.rememberedFor(item.id) }
    val origin = widgetOrigin(item.app.url).takeIf { item.app.microphone }
    val microphone = remember(changes, item.id, origin) { origin?.let { memory.microphone(item.id, it) } }
    val roomNames by produceState(emptyMap<String, String>(), places) {
        value = places.mapNotNull { it.roomId }.associateWith { widgets.roomName(it) }
    }
    val anything = places.isNotEmpty() || microphone != null
    PreferenceCategory(title = stringResource(R.string.app_permissions_title)) {
        ListItem(
            content = {
                Text(
                    text = stringResource(if (anything) R.string.app_permissions_description else R.string.app_permissions_none, item.name),
                    style = ElementTheme.typography.fontBodyMdRegular,
                    color = ElementTheme.colors.textSecondary,
                )
            },
        )
        places.forEach { place ->
            ListItem(
                content = {
                    Text(
                        text = place.roomId?.let { stringResource(R.string.app_permissions_in_room, roomNames[it] ?: it) }
                            ?: stringResource(R.string.app_permissions_no_room),
                        style = ElementTheme.typography.fontBodyLgMedium,
                    )
                },
            )
            if (place.capabilities.isNotEmpty()) {
                Remembered(
                    text = stringResource(R.string.app_permissions_allowed_to),
                    details = place.capabilities.joinToString("\n") { "• $it" },
                    onAskAgain = { memory.forget(item.id, place.roomId, RememberedChoice.Capabilities) },
                )
            }
            place.identity?.let { allowed ->
                Remembered(
                    text = stringResource(if (allowed) R.string.app_permissions_identity_allowed else R.string.app_permissions_identity_refused),
                    onAskAgain = { memory.forget(item.id, place.roomId, RememberedChoice.Identity) },
                )
            }
        }
        if (origin != null && microphone != null) {
            ListItem(content = { Text(stringResource(R.string.app_permissions_media), style = ElementTheme.typography.fontBodyLgMedium) })
            Remembered(
                text = stringResource(if (microphone) R.string.app_permissions_microphone_allowed else R.string.app_permissions_microphone_refused),
                onAskAgain = { memory.setMicrophone(item.id, origin, null) },
            )
        }
        if (anything) {
            OutlinedButton(
                text = stringResource(R.string.app_permissions_ask_again_all),
                onClick = { memory.forgetAll(item.id) },
                size = ButtonSize.Small,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

/** One remembered answer, with Ask again. */
@Composable
private fun Remembered(text: String, onAskAgain: () -> Unit, details: String? = null) {
    ListItem(
        content = { Text(text) },
        supportingContent = details?.let { { Text(it, style = ElementTheme.typography.fontBodySmRegular) } },
        trailingContent = ListItemContent.Custom {
            TextButton(text = stringResource(R.string.app_permissions_ask_again), onClick = onAskAgain, size = ButtonSize.Small)
        },
    )
}
