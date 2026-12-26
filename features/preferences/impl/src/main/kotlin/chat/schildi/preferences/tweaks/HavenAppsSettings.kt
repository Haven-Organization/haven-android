/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package chat.schildi.preferences.tweaks

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.preferences.impl.R
import io.element.android.features.social.api.HavenAccountDataStore
import io.element.android.features.social.api.HavenApp
import io.element.android.features.social.api.HavenAppIcon
import io.element.android.features.social.api.HavenAppItem
import io.element.android.features.social.api.HavenAppsService
import io.element.android.features.social.api.SocialSettings
import io.element.android.features.social.api.havenAppName
import io.element.android.features.widgets.api.HavenAppSettingsUi
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.components.list.SwitchListItem
import io.element.android.libraries.designsystem.components.preferences.PreferenceCategory
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconButton
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.Switch
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.ui.strings.CommonStrings
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Haven: Settings > Apps, like Haven Desktop's Apps tab: a switch for apps as a whole, then every app (built-in apps, and
 * widgets and games, bundled or added), each with a switch to show or hide it, and a Settings button, which shows its
 * settings here instead of the list. An added app is removed from its settings. Turning apps off greys out every app's
 * controls. Below is what games keep. All of it is in account data, shared with Haven Desktop, though above it all a switch
 * lets this device use its own apps switches, pinned apps and Social settings instead.
 */
@Composable
internal fun HavenAppsSettings(
    appsService: HavenAppsService,
    socialSettings: SocialSettings,
    appSettingsUi: HavenAppSettingsUi,
    accountData: HavenAccountDataStore,
    initialAppId: String? = null,
) {
    val prefs by appsService.appPreferences.collectAsState()
    val deviceOnly by accountData.deviceOnly.collectAsState()
    val widgetApps by appsService.widgetApps.collectAsState()
    val gameApps by appsService.gameApps.collectAsState()
    val scope = rememberCoroutineScope()
    var openAppId by remember { mutableStateOf(initialAppId) }
    var busy by remember { mutableStateOf(false) }

    openAppId?.let { appId ->
        val close = { openAppId = null }
        BackHandler { close() }
        val app = if (appId == HavenApp.Social.id) HavenAppItem.Builtin(HavenApp.Social) else (widgetApps + gameApps).firstOrNull { it.id == appId }
        // The app's name at the top, the bar's back arrow back to the apps list
        val page = LocalScPageOverride.current
        val title = app?.let { havenAppName(it) }
        DisposableEffect(page, title) {
            page?.title = title
            page?.onBack = close
            onDispose {
                page?.title = null
                page?.onBack = null
            }
        }
        if (appId == HavenApp.Social.id) {
            SocialAppSettings(socialSettings)
        } else {
            appSettingsUi.AppSettings(appId, onRemoved = close)
        }
        return
    }

    fun change(what: String, action: suspend () -> Result<Unit>) {
        busy = true
        scope.launch {
            action().onFailure { Timber.w(it, "Couldn't %s", what) }
            busy = false
        }
    }

    Column {
        SwitchListItem(
            headline = stringResource(R.string.haven_apps_device_only_title),
            supportingText = stringResource(R.string.haven_apps_device_only_summary),
            value = deviceOnly,
            enabled = !busy,
            onChange = { enabled -> change("switch between this device's settings and the shared ones") { accountData.setDeviceOnly(enabled) } },
        )
        SwitchListItem(
            headline = stringResource(R.string.haven_apps_enable_title),
            supportingText = stringResource(R.string.haven_apps_enable_summary),
            value = !prefs.disabled,
            enabled = !busy,
            onChange = { enabled -> change("turn apps on or off") { appsService.setAppsDisabled(!enabled) } },
        )
        val apps = HavenApp.entries.map { HavenAppItem.Builtin(it) } + widgetApps + gameApps
        // Every app's row as tall as the tallest (e.g. one whose room name takes two lines), so they're evenly spaced
        val density = LocalDensity.current
        var rowHeight by remember { mutableIntStateOf(0) }
        apps.forEach { app ->
            AppRow(
                modifier = Modifier
                    .onSizeChanged { size -> if (size.height > rowHeight) rowHeight = size.height }
                    .heightIn(min = with(density) { rowHeight.toDp() }),
                app = app,
                shown = app.id !in prefs.hidden,
                // Apps turned off: every app's controls are greyed out
                enabled = !prefs.disabled,
                onShowChange = { show -> change("show or hide an app") { appsService.setAppHidden(app.id, !show) } },
                onOpenSettings = { openAppId = app.id },
            )
        }
        appSettingsUi.GameData()
    }
}

/** One app: its icon, name and where it's from, its Settings button, and whether it shows. */
@Composable
private fun AppRow(
    modifier: Modifier,
    app: HavenAppItem,
    shown: Boolean,
    enabled: Boolean,
    onShowChange: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
) {
    ListItem(
        modifier = modifier,
        leadingContent = ListItemContent.Custom { HavenAppIcon(app, size = 40.dp) },
        // At most two lines each, cut off after that: every row is as tall as the tallest, so one very long name mustn't
        // make them all tall
        content = { Text(havenAppName(app), maxLines = MAX_LINES, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(
                maxLines = MAX_LINES,
                overflow = TextOverflow.Ellipsis,
                text = when (app) {
                    is HavenAppItem.Builtin -> stringResource(R.string.haven_apps_origin_builtin)
                    // Bundled first: a bundled app never shows a room (like Haven Desktop's appOrigin)
                    is HavenAppItem.Widget if app.isBundled -> stringResource(R.string.haven_apps_origin_builtin_widget)
                    is HavenAppItem.Game if app.isBundled -> stringResource(
                        if (app.app.flash) R.string.haven_apps_origin_builtin_flash else R.string.haven_apps_origin_builtin_game
                    )
                    is HavenAppItem.Widget -> app.roomName?.let { stringResource(R.string.haven_apps_origin_widget_from, it) }
                        ?: stringResource(R.string.haven_apps_origin_widget)
                    is HavenAppItem.Game -> if (app.app.flash) {
                        app.roomName?.let { stringResource(R.string.haven_apps_origin_flash_from, it) } ?: stringResource(R.string.haven_apps_origin_flash)
                    } else {
                        app.roomName?.let { stringResource(R.string.haven_apps_origin_game_from, it) } ?: stringResource(R.string.haven_apps_origin_game)
                    }
                }
            )
        },
        trailingContent = ListItemContent.Custom {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onOpenSettings, enabled = enabled) {
                    Icon(CompoundIcons.Settings(), contentDescription = stringResource(CommonStrings.common_settings))
                }
                Switch(checked = shown, onCheckedChange = onShowChange, enabled = enabled)
            }
        },
    )
}

private const val MAX_LINES = 2

/** Social's settings (Haven Desktop's "Apps: Social" page), in place of the apps list. */
@Composable
private fun SocialAppSettings(socialSettings: SocialSettings) {
    val crossPostReplies by socialSettings.crossPostReplies.collectAsState()
    val openRoomsAsSocial by socialSettings.openRoomsAsSocial.collectAsState()
    val scope = rememberCoroutineScope()
    Column {
        PreferenceCategory(title = stringResource(R.string.haven_apps_social_posting)) {
            SwitchListItem(
                headline = stringResource(R.string.haven_social_cross_post_replies),
                supportingText = stringResource(R.string.haven_social_cross_post_replies_description),
                value = crossPostReplies,
                onChange = { enabled -> scope.launch { socialSettings.setCrossPostReplies(enabled) } },
            )
        }
        // Haven Desktop's Social settings, "Rooms" section
        PreferenceCategory(title = stringResource(R.string.haven_apps_social_rooms)) {
            SwitchListItem(
                headline = stringResource(R.string.haven_social_open_rooms_as_social),
                supportingText = stringResource(R.string.haven_social_open_rooms_as_social_description),
                value = openRoomsAsSocial,
                onChange = { enabled -> scope.launch { socialSettings.setOpenRoomsAsSocial(enabled) } },
            )
        }
    }
}
