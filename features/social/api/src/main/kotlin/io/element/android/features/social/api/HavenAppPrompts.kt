/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.api

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.libraries.designsystem.components.avatar.Avatar
import io.element.android.libraries.designsystem.components.avatar.AvatarData
import io.element.android.libraries.designsystem.components.avatar.AvatarSize
import io.element.android.libraries.designsystem.components.avatar.AvatarType
import io.element.android.libraries.designsystem.components.dialogs.ErrorDialog
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.Checkbox
import io.element.android.libraries.designsystem.theme.components.FilledTextField
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.ModalBottomSheet
import io.element.android.libraries.designsystem.theme.components.OutlinedButton
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val WAIT_MS = 1000L

/** One way to go on, in [HavenAppPrompts.choose]. */
data class AppChoice<T>(
    val value: T,
    val label: String,
    /** What choosing it means, under its button. */
    val caption: String? = null,
    val primary: Boolean = false,
    val destructive: Boolean = false,
)

/** A room to pick, or to show as a place. */
data class AppRoom(
    val roomId: String,
    val name: String,
    val avatarUrl: String?,
)

/**
 * Haven: the questions widget and game apps ask the user, like Haven Desktop's ChoiceDialog and RoomPickerDialog. Show
 * [HavenAppPromptsHost] with it.
 */
@Stable
class HavenAppPrompts {
    internal sealed interface Prompt {
        class Choose(
            val title: String,
            val text: String,
            val choices: List<AppChoice<*>>,
            val wait: Boolean,
            val answer: CompletableDeferred<Any?>,
            /** With it, a "remember this" box: the answer is then a [Remembering]. */
            val rememberLabel: String? = null,
        ) : Prompt

        class PickRoom(val title: String, val text: String, val rooms: List<AppRoom>, val answer: CompletableDeferred<AppRoom?>) : Prompt

        class Error(val title: String, val text: String, val answer: CompletableDeferred<Unit>) : Prompt
    }

    internal var prompt by mutableStateOf<Prompt?>(null)

    /** One at a time: a question that took another's place would get the answer meant for that one. */
    private val one = Mutex()

    private suspend fun <T> show(prompt: Prompt, answer: CompletableDeferred<T>): T = one.withLock {
        this.prompt = prompt
        try {
            answer.await()
        } finally {
            if (this.prompt === prompt) this.prompt = null
        }
    }

    /**
     * Asks the user to choose. Null when they canceled. With [wait], for what an app can have asked at any moment, it takes no
     * choice for a moment, so a tap meant for something else isn't one.
     */
    suspend fun <T : Any> choose(title: String, text: String, choices: List<AppChoice<T>>, wait: Boolean = false): T? {
        val answer = CompletableDeferred<Any?>()
        @Suppress("UNCHECKED_CAST")
        return show(Prompt.Choose(title, text, choices, wait, answer), answer) as T?
    }

    /**
     * As [choose], with a box to tick for the app to remember the answer, [rememberLabel]. Null when they canceled, which is
     * never remembered.
     */
    suspend fun <T : Any> chooseRemembering(
        title: String,
        text: String,
        choices: List<AppChoice<T>>,
        rememberLabel: String,
        wait: Boolean = false,
    ): Remembering<T>? {
        val answer = CompletableDeferred<Any?>()
        @Suppress("UNCHECKED_CAST")
        return show(Prompt.Choose(title, text, choices, wait, answer, rememberLabel), answer) as Remembering<T>?
    }

    /** An answer, and whether to remember it. */
    data class Remembering<T>(val value: T, val remember: Boolean)

    /** Asks the user for one of [rooms]. Null when they canceled. */
    suspend fun pickRoom(title: String, text: String, rooms: List<AppRoom>): AppRoom? {
        val answer = CompletableDeferred<AppRoom?>()
        return show(Prompt.PickRoom(title, text, rooms, answer), answer)
    }

    suspend fun error(title: String, text: String) {
        val answer = CompletableDeferred<Unit>()
        show(Prompt.Error(title, text, answer), answer)
    }
}

@Composable
fun rememberHavenAppPrompts(): HavenAppPrompts = remember { HavenAppPrompts() }

@Composable
fun HavenAppPromptsHost(prompts: HavenAppPrompts) {
    when (val prompt = prompts.prompt) {
        null -> Unit
        is HavenAppPrompts.Prompt.Error -> ErrorDialog(
            title = prompt.title,
            content = prompt.text,
            onSubmit = {
                prompts.prompt = null
                prompt.answer.complete(Unit)
            },
        )
        is HavenAppPrompts.Prompt.Choose -> ChoiceSheet(prompt) { answer, remember ->
            prompts.prompt = null
            prompt.answer.complete(if (prompt.rememberLabel != null && answer != null) HavenAppPrompts.Remembering(answer, remember) else answer)
        }
        is HavenAppPrompts.Prompt.PickRoom -> RoomSheet(prompt) { answer ->
            prompts.prompt = null
            prompt.answer.complete(answer)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoiceSheet(prompt: HavenAppPrompts.Prompt.Choose, onAnswer: (Any?, Boolean) -> Unit) {
    var ready by remember(prompt) { mutableStateOf(!prompt.wait) }
    var remembered by remember(prompt) { mutableStateOf(false) }
    LaunchedEffect(prompt) {
        delay(WAIT_MS)
        ready = true
    }
    ModalBottomSheet(onDismissRequest = { onAnswer(null, false) }, scrollable = false) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(prompt.title, style = ElementTheme.typography.fontHeadingSmMedium, color = ElementTheme.colors.textPrimary)
            Text(prompt.text, style = ElementTheme.typography.fontBodyMdRegular, color = ElementTheme.colors.textSecondary)
            prompt.rememberLabel?.let { label ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { remembered = !remembered },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = remembered, onCheckedChange = { remembered = it })
                    Text(label, style = ElementTheme.typography.fontBodyMdRegular, color = ElementTheme.colors.textPrimary)
                }
            }
            prompt.choices.forEach { choice ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (choice.primary || choice.destructive) {
                        Button(
                            text = choice.label,
                            onClick = { onAnswer(choice.value, remembered) },
                            destructive = choice.destructive,
                            enabled = ready,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        OutlinedButton(
                            text = choice.label,
                            onClick = { onAnswer(choice.value, remembered) },
                            enabled = ready,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    choice.caption?.let {
                        Text(it, style = ElementTheme.typography.fontBodySmRegular, color = ElementTheme.colors.textSecondary)
                    }
                }
            }
            TextButton(text = stringResource(R.string.haven_apps_cancel), onClick = { onAnswer(null, false) }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoomSheet(prompt: HavenAppPrompts.Prompt.PickRoom, onAnswer: (AppRoom?) -> Unit) {
    val queryState = rememberTextFieldState()
    val query = queryState.text.toString()
    val found = remember(query, prompt) {
        val wanted = query.trim()
        if (wanted.isEmpty()) prompt.rooms else prompt.rooms.filter { it.name.contains(wanted, ignoreCase = true) }
    }
    ModalBottomSheet(onDismissRequest = { onAnswer(null) }, scrollable = false) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(prompt.title, style = ElementTheme.typography.fontHeadingSmMedium, color = ElementTheme.colors.textPrimary)
            Text(prompt.text, style = ElementTheme.typography.fontBodyMdRegular, color = ElementTheme.colors.textSecondary)
            FilledTextField(
                state = queryState,
                placeholder = { Text(stringResource(R.string.haven_apps_search_rooms)) },
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth(),
            )
            if (found.isEmpty()) {
                Text(
                    text = stringResource(if (query.isBlank()) R.string.haven_apps_no_rooms else R.string.haven_apps_no_rooms_match),
                    color = ElementTheme.colors.textSecondary,
                )
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(found, key = { it.roomId }) { room ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onAnswer(room) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppRoomAvatar(room)
                        Spacer(Modifier.width(12.dp))
                        Text(room.name, maxLines = 1, overflow = TextOverflow.Ellipsis, color = ElementTheme.colors.textPrimary)
                    }
                }
            }
        }
    }
}

@Composable
private fun AppRoomAvatar(room: AppRoom) {
    Avatar(
        avatarData = AvatarData(room.roomId, room.name, room.avatarUrl, AvatarSize.SearchRoomListItem),
        avatarType = AvatarType.Room(),
    )
}

/** Somewhere an app can be: the icon next to it. */
sealed interface AppPlace {
    data object Account : AppPlace

    data object None : AppPlace

    /** A room, or null for one the user isn't in. */
    data class Room(val room: AppRoom?) : AppPlace
}

data class AppPlaceOption(
    val key: String,
    val label: String,
    val place: AppPlace,
    val active: Boolean,
    val onSelect: () -> Unit,
)

/** The places an app can be in, to choose between, like Haven Desktop's LocationMenu. [options] is null while they load. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HavenAppPlaceSheet(
    title: String,
    description: String,
    options: List<AppPlaceOption>?,
    onChooseRoom: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, scrollable = false) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
        ) {
            Text(title, style = ElementTheme.typography.fontHeadingSmMedium, color = ElementTheme.colors.textPrimary)
            Text(
                text = description,
                style = ElementTheme.typography.fontBodyMdRegular,
                color = ElementTheme.colors.textSecondary,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            if (options == null) {
                Text(stringResource(R.string.haven_apps_loading), color = ElementTheme.colors.textSecondary, modifier = Modifier.padding(vertical = 12.dp))
            }
            options.orEmpty().forEach { option ->
                PlaceRow(option.label, option.place, option.active) {
                    onDismiss()
                    option.onSelect()
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onDismiss()
                        onChooseRoom()
                    }
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(CompoundIcons.Search(), contentDescription = null, tint = ElementTheme.colors.iconSecondary)
                Spacer(Modifier.width(16.dp))
                Text(stringResource(R.string.haven_apps_choose_room), color = ElementTheme.colors.textPrimary)
            }
        }
    }
}

@Composable
private fun PlaceRow(label: String, place: AppPlace, active: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = ElementTheme.colors.iconSecondary
        when (place) {
            AppPlace.Account -> Icon(CompoundIcons.UserProfile(), contentDescription = null, tint = tint)
            AppPlace.None -> Icon(CompoundIcons.Block(), contentDescription = null, tint = tint)
            is AppPlace.Room -> place.room?.let { AppRoomAvatar(it) } ?: Icon(CompoundIcons.Room(), contentDescription = null, tint = tint)
        }
        Spacer(Modifier.width(if (place is AppPlace.Room && place.room != null) 8.dp else 16.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, color = ElementTheme.colors.textPrimary, modifier = Modifier.weight(1f))
        if (active) Icon(CompoundIcons.Check(), contentDescription = null, tint = ElementTheme.colors.iconAccentPrimary)
    }
}
