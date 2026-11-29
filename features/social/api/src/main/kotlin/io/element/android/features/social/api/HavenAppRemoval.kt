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
import io.element.android.libraries.designsystem.components.dialogs.ConfirmationDialog
import io.element.android.libraries.designsystem.components.dialogs.ErrorDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Haven: removing a widget or game app from Apps, wherever it's done from (the bars' menu, the widget's page, a room's
 * extensions, Settings > Apps), always after a confirmation saying it stays in its room, like Haven Desktop. [request]
 * asks; show [HavenAppRemovalDialogs] with it for the confirmation (and an error if it couldn't be removed).
 */
@Stable
class HavenAppRemoval internal constructor(
    private val appsService: HavenAppsService,
    private val scope: CoroutineScope,
) {
    internal var pending by mutableStateOf<HavenAppItem?>(null)
    internal var failed by mutableStateOf(false)

    /** Asks to remove [app] (a widget or game app; built-in apps can't be removed), showing the confirmation. */
    fun request(app: HavenAppItem) {
        if (app !is HavenAppItem.Builtin) pending = app
    }

    internal fun confirm(app: HavenAppItem) {
        pending = null
        scope.launch {
            when (app) {
                is HavenAppItem.Builtin -> Result.success(Unit)
                is HavenAppItem.Widget -> appsService.removeWidgetApp(app.id)
                is HavenAppItem.Game -> appsService.removeGameApp(app.id)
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
        val (name, roomName, descriptionRes) = when (app) {
            is HavenAppItem.Builtin -> return@let
            is HavenAppItem.Widget -> Triple(app.name, app.roomName, R.string.haven_apps_remove_widget_description)
            is HavenAppItem.Game -> Triple(app.name, app.roomName, R.string.haven_apps_remove_game_description)
        }
        val room = roomName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.haven_apps_its_room)
        ConfirmationDialog(
            title = stringResource(R.string.haven_apps_remove_title, name),
            content = stringResource(descriptionRes, name, room),
            submitText = stringResource(R.string.haven_apps_remove_confirm),
            destructiveSubmit = true,
            onSubmitClick = { removal.confirm(app) },
            onDismiss = { removal.pending = null },
        )
    }
    if (removal.failed) {
        ErrorDialog(
            title = stringResource(R.string.haven_apps_remove_failed_title),
            content = stringResource(R.string.haven_apps_remove_failed_description),
            onSubmit = { removal.failed = false },
        )
    }
}

/** The widget app [appId] among [widgetApps], for [HavenAppRemoval.request] where only its id is known. */
fun widgetAppOf(widgetApps: List<HavenAppItem.Widget>, appId: String): HavenAppItem.Widget? = widgetApps.firstOrNull { it.id == appId }

/** The game app [appId] among [gameApps], for [HavenAppRemoval.request] where only its id is known. */
fun gameAppOf(gameApps: List<HavenAppItem.Game>, appId: String): HavenAppItem.Game? = gameApps.firstOrNull { it.id == appId }
