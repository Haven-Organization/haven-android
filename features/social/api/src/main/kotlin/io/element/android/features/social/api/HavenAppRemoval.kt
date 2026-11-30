/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.api

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.element.android.libraries.designsystem.components.dialogs.ErrorDialog
import io.element.android.libraries.designsystem.components.dialogs.ListDialog
import io.element.android.libraries.designsystem.components.list.CheckboxListItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Haven: removing a widget or game app from Apps, wherever it's done from (the bars' menu, the app's page, a room's
 * extensions, a game's card, its settings), always after a confirmation, like Haven Desktop. [request] asks; show
 * [HavenAppRemovalDialogs] with it for the confirmation (and an error if it couldn't be removed).
 *
 * A game's saves and moves stay in the user's account unless they say otherwise, so adding it again brings them back.
 */
@Stable
class HavenAppRemoval internal constructor(
    private val appsService: HavenAppsService,
    private val scope: CoroutineScope,
) {
    internal var pending by mutableStateOf<HavenAppItem?>(null)
    internal var hasData by mutableStateOf(false)
    internal var deleteData by mutableStateOf(false)
    internal var failed by mutableStateOf(false)
    private var onConfirmed: (suspend () -> Unit)? = null

    /**
     * Asks to remove [app] (a widget or game the user added; others can't be removed), showing the confirmation. [before]
     * is run once it's confirmed, such as to stop a game that would write its save back.
     */
    fun request(app: HavenAppItem, before: (suspend () -> Unit)? = null) {
        if (app.isBundled) return
        onConfirmed = before
        hasData = false
        deleteData = false
        scope.launch {
            if (app is HavenAppItem.Game) {
                hasData = runCatching { appsService.gameData.hasData(app.app) }.getOrDefault(false)
            }
            pending = app
        }
    }

    internal fun confirm(app: HavenAppItem) {
        pending = null
        scope.launch {
            runCatching {
                onConfirmed?.invoke()
                if (deleteData && app is HavenAppItem.Game) appsService.gameData.deleteData(app.app)
                appsService.removeApp(app.id).getOrThrow()
            }.onFailure {
                Timber.e(it, "Couldn't remove an app from Apps")
                failed = true
            }
        }
    }
}

@Composable
fun rememberHavenAppRemoval(appsService: HavenAppsService): HavenAppRemoval {
    val scope = rememberCoroutineScope()
    return remember(appsService, scope) { HavenAppRemoval(appsService, scope) }
}

/** The confirmation for [removal]'s requested app, and the error when it couldn't be removed. */
@Composable
fun HavenAppRemovalDialogs(removal: HavenAppRemoval) {
    removal.pending?.let { app ->
        val name = havenAppName(app)
        val (hasOrigin, roomName, descriptionRes) = when (app) {
            is HavenAppItem.Builtin -> return@let
            is HavenAppItem.Widget -> Triple(app.app.linked != null, app.roomName, R.string.haven_apps_remove_widget_description)
            is HavenAppItem.Game -> Triple(app.app.origin != null, app.roomName, R.string.haven_apps_remove_game_description)
        }
        val room = roomName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.haven_apps_its_room)
        ListDialog(
            title = stringResource(R.string.haven_apps_remove_title, name),
            subtitle = if (hasOrigin) stringResource(descriptionRes, name, room) else stringResource(R.string.haven_apps_remove_description, name),
            submitText = stringResource(R.string.haven_apps_remove_confirm),
            destructiveSubmit = true,
            applyPaddingToContents = false,
            onSubmit = { removal.confirm(app) },
            onDismissRequest = { removal.pending = null },
        ) {
            if (removal.hasData) {
                item {
                    CheckboxListItem(
                        headline = stringResource(R.string.haven_apps_remove_data),
                        checked = removal.deleteData,
                        onChange = { removal.deleteData = it },
                    )
                }
            }
        }
    }
    if (removal.failed) {
        ErrorDialog(
            title = stringResource(R.string.haven_apps_remove_failed_title),
            content = stringResource(R.string.haven_apps_remove_failed_description),
            onSubmit = { removal.failed = false },
        )
    }
}
