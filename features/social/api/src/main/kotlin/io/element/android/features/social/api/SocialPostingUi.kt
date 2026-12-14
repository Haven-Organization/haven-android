/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.api

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.libraries.designsystem.theme.components.RadioButton
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.matrix.api.core.RoomId
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The posting choices (as in Haven Desktop's SocialPostingSetting), each with what it means. None is selected when
 * [selected] is null: the room hasn't made a choice.
 */
@Composable
fun SocialPostingOptions(
    isProfile: Boolean,
    selected: SocialPostingMode?,
    onSelect: (SocialPostingMode) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Column(modifier.selectableGroup()) {
        SocialPostingMode.entries.forEach { mode ->
            val (label, description) = when (mode) {
                SocialPostingMode.Anyone -> R.string.haven_social_posting_anyone to R.string.haven_social_posting_anyone_description
                SocialPostingMode.Trusted -> if (isProfile) {
                    R.string.haven_social_posting_trusted_profile to R.string.haven_social_posting_trusted_profile_description
                } else {
                    R.string.haven_social_posting_trusted_group to R.string.haven_social_posting_trusted_group_description
                }
                SocialPostingMode.Closed -> if (isProfile) {
                    R.string.haven_social_posting_closed_profile to R.string.haven_social_posting_closed_profile_description
                } else {
                    R.string.haven_social_posting_closed_group to R.string.haven_social_posting_closed_group_description
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = enabled) { onSelect(mode) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = selected == mode, onClick = { onSelect(mode) }, enabled = enabled)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(label), style = ElementTheme.typography.fontBodyLgRegular, color = ElementTheme.colors.textPrimary)
                    Text(stringResource(description), style = ElementTheme.typography.fontBodySmRegular, color = ElementTheme.colors.textSecondary)
                }
            }
        }
    }
}

/**
 * "Who can post" for an existing profile or group, saved as it's changed (Security & privacy). Nothing for other rooms.
 * A room that hasn't made a choice shows none selected, and says how it behaves until one is made.
 */
@Composable
fun SocialPostingSection(
    roomId: RoomId,
    service: SocialChatService,
    canChange: Boolean,
    modifier: Modifier = Modifier,
) {
    val stateFlow = remember(roomId) { service.postingState(roomId).map { Loaded(it) } }
    val loaded by androidx.compose.runtime.produceState<Loaded?>(null, stateFlow) { stateFlow.collect { value = it } }
    val state = loaded?.state ?: return
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(modifier) {
        Text(
            text = stringResource(R.string.haven_social_posting_title),
            style = ElementTheme.typography.fontBodyLgMedium,
            color = ElementTheme.colors.textPrimary,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.haven_social_posting_description),
            style = ElementTheme.typography.fontBodyMdRegular,
            color = ElementTheme.colors.textSecondary,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        if (state.mode == null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(if (state.isProfile) R.string.haven_social_posting_unchosen_profile else R.string.haven_social_posting_unchosen_group),
                style = ElementTheme.typography.fontBodyMdRegular,
                color = ElementTheme.colors.textSecondary,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        SocialPostingOptions(
            isProfile = state.isProfile,
            selected = state.mode,
            enabled = canChange && !saving,
            onSelect = { mode ->
                // Choosing saves it, even the option nearest how the room behaves now (it isn't chosen until then)
                if (mode == state.mode) return@SocialPostingOptions
                saving = true
                error = null
                scope.launch {
                    service.setPostingMode(roomId, mode).onFailure { error = it.message ?: it.toString() }
                    saving = false
                }
            },
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        error?.let {
            Text(
                text = stringResource(R.string.haven_social_posting_error, it),
                style = ElementTheme.typography.fontBodySmRegular,
                color = ElementTheme.colors.textCriticalPrimary,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }
}

/** A level posting can take, in Roles & Permissions. */
private class PostLevelOption(val level: Int, private val label: Int, private val custom: Boolean = false) :
    io.element.android.libraries.designsystem.components.preferences.DropdownOption {
    @Composable
    override fun getText(): String = if (custom) stringResource(label, level) else stringResource(label)

    override fun equals(other: Any?) = other is PostLevelOption && other.level == level
    override fun hashCode() = level
}

/**
 * Roles & Permissions' "Post to the profile or group's timeline", saved as it's changed. Shown for every profile and
 * group, also one that hasn't set it: it then shows the level posting takes without it, and choosing one sets it.
 */
@Composable
fun SocialPostPermissionRow(
    roomId: RoomId,
    service: SocialChatService,
    canChange: Boolean,
    modifier: Modifier = Modifier,
) {
    val stateFlow = remember(roomId) { service.postingState(roomId).map { Loaded(it) } }
    val loaded by androidx.compose.runtime.produceState<Loaded?>(null, stateFlow) { stateFlow.collect { value = it } }
    val state = loaded?.state ?: return
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val standard = listOfNotNull(
        PostLevelOption(state.usersDefault, R.string.haven_social_post_level_everyone),
        PostLevelOption(10, R.string.haven_social_post_level_trusted).takeIf { 10 > state.usersDefault },
        PostLevelOption(50, R.string.haven_social_post_level_moderators),
        PostLevelOption(100, R.string.haven_social_post_level_admins),
    ).distinctBy { it.level }
    val selected = standard.firstOrNull { it.level == state.rootPostLevel }
        ?: PostLevelOption(state.rootPostLevel, R.string.haven_social_post_level_custom, custom = true)
    val options = (standard + selected).distinctBy { it.level }.sortedByDescending { it.level }
    Column(modifier) {
        io.element.android.libraries.designsystem.components.preferences.PreferenceDropdown(
            title = stringResource(R.string.haven_social_post_permission),
            selectedOption = selected,
            options = kotlinx.collections.immutable.persistentListOf(*options.toTypedArray()),
            enabled = canChange && !saving,
            onSelectOption = { option ->
                saving = true
                error = null
                scope.launch {
                    service.setRootPostLevel(roomId, option.level).onFailure { error = it.message ?: it.toString() }
                    saving = false
                }
            },
        )
        error?.let {
            Text(
                text = stringResource(R.string.haven_social_posting_error, it),
                style = ElementTheme.typography.fontBodySmRegular,
                color = ElementTheme.colors.textCriticalPrimary,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }
}

/** A loaded posting state (null inside: not a profile or group), told apart from not loaded yet. */
private class Loaded(val state: SocialPostingState?)
