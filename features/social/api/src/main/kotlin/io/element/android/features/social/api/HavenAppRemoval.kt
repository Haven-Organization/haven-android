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
 * Haven: removing a widget app from Apps, wherever it's done from (the bars' menu, the widget's page, a room's extensions,
 * Settings > Apps), always after a confirmation saying it stays in its room, like Haven Desktop. [request] asks; show
 * [HavenAppRemovalDialogs] with it for the confirmation (and an error if it couldn't be removed).
 */
@Stable
class HavenAppRemoval internal constructor(
    private val appsService: HavenAppsService,
    private val scope: CoroutineScope,
) {
    internal var pending by mutableStateOf<HavenAppItem.Widget?>(null)
    internal var failed by mutableStateOf(false)

    /** Asks to remove [app], showing the confirmation. */
    fun request(app: HavenAppItem.Widget) {
        pending = app
    }

    internal fun confirm(app: HavenAppItem.Widget) {
        pending = null
        scope.launch {
            appsService.removeWidgetApp(app.id).onFailure {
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
        val room = app.roomName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.haven_apps_its_room)
        ConfirmationDialog(
            title = stringResource(R.string.haven_apps_remove_title, app.name),
            content = stringResource(R.string.haven_apps_remove_widget_description, app.name, room),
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
