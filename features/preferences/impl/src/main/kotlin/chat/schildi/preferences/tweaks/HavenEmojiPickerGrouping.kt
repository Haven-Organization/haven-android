/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package chat.schildi.preferences.tweaks

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import chat.schildi.lib.R
import io.element.android.compound.theme.ElementTheme
import io.element.android.libraries.designsystem.components.dialogs.ListOption
import io.element.android.libraries.designsystem.components.dialogs.SingleSelectionDialog
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.emoji.api.imagepacks.EmojiPickerSettings
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.launch

/**
 * Haven: Haven Desktop's "Group emoji & stickers in picker by" (By Room / By Pack). It's kept with the account, like on
 * Desktop, unless this device uses its own settings (Settings > Apps).
 */
@Composable
internal fun HavenEmojiPickerGrouping(settings: EmojiPickerSettings) {
    val byRoom by settings.groupByRoom.collectAsState()
    val scope = rememberCoroutineScope()
    var choosing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { settings.refresh() }

    val byRoomName = stringResource(R.string.haven_emoji_picker_grouping_room)
    val byPackName = stringResource(R.string.haven_emoji_picker_grouping_pack)
    ListItem(
        content = { Text(stringResource(R.string.haven_emoji_picker_grouping_title)) },
        supportingContent = { Text(stringResource(R.string.haven_emoji_picker_grouping_summary)) },
        trailingContent = ListItemContent.Custom {
            Text(if (byRoom) byRoomName else byPackName, color = ElementTheme.colors.textSecondary)
        },
        onClick = { choosing = true },
    )
    if (choosing) {
        SingleSelectionDialog(
            title = stringResource(R.string.haven_emoji_picker_grouping_title),
            options = persistentListOf(ListOption(byRoomName), ListOption(byPackName)),
            initialSelection = if (byRoom) 0 else 1,
            onSelectOption = { index ->
                choosing = false
                scope.launch { settings.setGroupByRoom(index == 0) }
            },
            onDismissRequest = { choosing = false },
        )
    }
}
