/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.preferences.impl.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import chat.schildi.lib.R as ScR
import chat.schildi.lib.preferences.LocalScPreferencesStore
import chat.schildi.lib.preferences.ScPrefs
import chat.schildi.lib.preferences.value
import io.element.android.libraries.designsystem.components.preferences.DropdownOption
import io.element.android.libraries.designsystem.components.preferences.PreferenceDropdown
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.launch

private class LargeVideoPromptOption(val key: String, private val index: Int) : DropdownOption {
    @Composable
    override fun getText(): String = stringArrayResource(ScR.array.haven_large_video_prompt_names)[index]
}

/** Haven: from what size the send screen asks whether to re-encode a video ([ScPrefs.HAVEN_LARGE_VIDEO_PROMPT]). */
@Composable
internal fun HavenLargeVideoPromptPreference() {
    val store = LocalScPreferencesStore.current
    val scope = rememberCoroutineScope()
    val current = ScPrefs.HAVEN_LARGE_VIDEO_PROMPT.value()
    val options = ScPrefs.LargeVideoPrompt.ALL.mapIndexed { index, key -> LargeVideoPromptOption(key, index) }.toImmutableList()
    PreferenceDropdown(
        title = stringResource(ScR.string.haven_large_video_prompt_title),
        supportingText = stringResource(ScR.string.haven_large_video_prompt_summary),
        selectedOption = options.firstOrNull { it.key == current } ?: options.first { it.key == ScPrefs.HAVEN_LARGE_VIDEO_PROMPT.defaultValue },
        options = options,
        onSelectOption = { option -> scope.launch { store.setSetting(ScPrefs.HAVEN_LARGE_VIDEO_PROMPT, option.key) } },
    )
}
