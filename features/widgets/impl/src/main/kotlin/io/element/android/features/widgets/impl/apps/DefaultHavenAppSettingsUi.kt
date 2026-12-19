/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.zacsweers.metro.ContributesBinding
import io.element.android.compound.theme.ElementTheme
import io.element.android.libraries.designsystem.theme.components.IconButton
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.social.api.AppSettings
import io.element.android.features.social.api.GameApp
import io.element.android.features.social.api.GameSaves
import io.element.android.features.social.api.HavenAppItem
import io.element.android.features.social.api.HavenAppPromptsHost
import io.element.android.features.social.api.HavenAppRemovalDialogs
import io.element.android.features.social.api.HavenAppsService
import io.element.android.features.social.api.rememberHavenAppPrompts
import io.element.android.features.social.api.rememberHavenAppRemoval
import io.element.android.features.widgets.api.HavenAppSettingsUi
import io.element.android.features.widgets.impl.R
import io.element.android.features.widgets.impl.webxdc.GameAction
import io.element.android.features.widgets.impl.webxdc.GameFiles
import io.element.android.features.widgets.impl.webxdc.GameManager
import io.element.android.features.widgets.impl.webxdc.GameMovesSheet
import io.element.android.features.widgets.impl.webxdc.GamePause
import io.element.android.features.widgets.impl.webxdc.GameSavesSheet
import io.element.android.features.widgets.impl.webxdc.GameStorage
import io.element.android.features.widgets.impl.webxdc.StoredGame
import io.element.android.features.widgets.impl.worldrelay.WorldRelayConsent
import io.element.android.features.widgets.impl.worldrelay.WorldRelaySettings
import io.element.android.features.widgets.impl.worldrelay.WorldRelays
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.components.preferences.PreferenceCategory
import io.element.android.libraries.designsystem.theme.components.ButtonSize
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.OutlinedButton
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.di.SessionScope
import kotlinx.coroutines.launch
import timber.log.Timber

@ContributesBinding(SessionScope::class)
class DefaultHavenAppSettingsUi(
    private val appsService: HavenAppsService,
    private val games: GameManager,
    private val storage: GameStorage,
    private val files: GameFiles,
    private val widgets: WidgetManager,
    private val relayConsent: WorldRelayConsent,
    private val relays: WorldRelays,
    private val permissionMemory: AppPermissionMemory,
) : HavenAppSettingsUi {
    @Composable
    override fun AppSettings(appId: String, onRemoved: () -> Unit) {
        val widgetApps by appsService.widgetApps.collectAsState()
        val gameApps by appsService.gameApps.collectAsState()
        val item = widgetApps.firstOrNull { it.id == appId } ?: gameApps.firstOrNull { it.id == appId }
        LaunchedEffect(item == null) { if (item == null) onRemoved() }
        Column {
            when (item) {
                is HavenAppItem.Widget -> WidgetSettings(item)
                is HavenAppItem.Game -> GameSettings(item.app)
                else -> return@Column
            }
            if (!item.isBundled) {
                val removal = rememberHavenAppRemoval(appsService)
                HavenAppRemovalDialogs(removal)
                PreferenceCategory(title = stringResource(R.string.games_remove_title)) {
                    OutlinedButton(
                        text = stringResource(R.string.widgets_remove_from_apps),
                        onClick = { removal.request(item) },
                        destructive = true,
                        size = ButtonSize.Small,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }

    @Composable
    private fun WidgetSettings(item: HavenAppItem.Widget) {
        val scope = rememberCoroutineScope()
        val prompts = rememberHavenAppPrompts()
        val settings by appsService.appSettings.collectAsState()
        var showRooms by remember { mutableStateOf(false) }
        val current by produceState("", item.app, settings[item.id]) { value = widgets.describeRoom(item.app) }
        PreferenceCategory(title = stringResource(R.string.widgets_room_title)) {
            Choice(current, stringResource(R.string.widgets_room_description)) { showRooms = true }
        }
        WorldRelaySettings(item.app, item.name, relayConsent, relays)
        AppPermissionsSettings(item, permissionMemory, widgets)
        if (showRooms) {
            WidgetRoomSheet(widgets, item.app, onDismiss = { showRooms = false }) { action -> scope.launch { action(prompts) } }
        }
        HavenAppPromptsHost(prompts)
    }

    @Composable
    private fun GameSettings(app: GameApp) {
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        val prompts = rememberHavenAppPrompts()
        val allSettings by appsService.appSettings.collectAsState()
        val settings = allSettings[app.id] ?: AppSettings()
        val changes by storage.changes.collectAsState()
        var showSaves by remember { mutableStateOf(false) }
        var showMoves by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        fun change(action: GameAction) {
            if (busy) return
            busy = true
            scope.launch {
                try {
                    action(prompts, GamePause.NotRunning)
                } finally {
                    busy = false
                }
            }
        }
        val saves by produceState("", app, settings) { value = games.describe(games.savesOf(app)) }
        PreferenceCategory(title = stringResource(R.string.games_save_title)) {
            Choice(saves, stringResource(R.string.games_saves_description)) { if (!busy) showSaves = true }
        }
        if (!app.flash) {
            val moves by produceState("", app, settings) { value = games.describe(games.movesOf(app)) }
            PreferenceCategory(title = stringResource(R.string.games_moves_title)) {
                Choice(moves, stringResource(R.string.games_moves_description)) { if (!busy) showMoves = true }
            }
        }
        val stored by produceState<List<StoredGame>>(emptyList(), app, settings, changes) { value = storage.inUse(app) }
        val kept = stored.flatMap { game ->
            listOfNotNull(
                when {
                    game.saveInFile -> stringResource(R.string.games_stored_save_file)
                    game.saveBytes > 0 -> stringResource(R.string.games_stored_save, Formatter.formatShortFileSize(context, game.saveBytes.toLong()))
                    else -> null
                },
                movesText(game),
            )
        }
        PreferenceCategory(title = stringResource(R.string.games_stored_title)) {
            ListItem(
                content = { Text(if (kept.isEmpty()) stringResource(R.string.games_stored_nothing) else kept.joinToString(", ")) },
                trailingContent = ListItemContent.Custom {
                    OutlinedButton(
                        text = stringResource(R.string.games_reset_button),
                        onClick = { change { prompts, pause -> games.reset(app, prompts, pause) } },
                        enabled = !busy && stored.isNotEmpty(),
                        destructive = true,
                        size = ButtonSize.Small,
                    )
                },
            )
        }
        if (showSaves) GameSavesSheet(games, app, onDismiss = { showSaves = false }, onChange = ::change)
        if (showMoves) GameMovesSheet(games, app, onDismiss = { showMoves = false }, onChange = ::change)
        HavenAppPromptsHost(prompts)
    }

    @Composable
    private fun movesText(game: StoredGame): String? = if (game.movesBytes > 0) {
        stringResource(R.string.games_stored_moves, game.moveCount, Formatter.formatShortFileSize(LocalContext.current, game.movesBytes.toLong()))
    } else {
        null
    }

    @Composable
    private fun Choice(current: String, description: String, onClick: () -> Unit) {
        ListItem(
            content = { Text(current, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text(description) },
            onClick = onClick,
        )
    }

    @Composable
    override fun GameData() {
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        val prompts = rememberHavenAppPrompts()
        val changes by storage.changes.collectAsState()
        val stored by produceState<List<StoredGame>>(emptyList(), changes) {
            value = runCatching { storage.list() }.onFailure { Timber.w(it, "Couldn't list what games keep") }.getOrDefault(emptyList())
        }
        fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
        if (stored.isNotEmpty()) {
            PreferenceCategory(title = stringResource(R.string.games_data_title)) {
                Text(
                    text = stringResource(R.string.games_data_description, size(stored.sumOf { (it.saveBytes + it.movesBytes).toLong() })),
                    style = ElementTheme.typography.fontBodyMdRegular,
                    color = ElementTheme.colors.textSecondary,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                stored.forEach { game -> StoredGameRow(game) { scope.launch { games.clear(game, prompts) } } }
            }
        }
        var cacheChanges by remember { mutableIntStateOf(0) }
        val gameApps by appsService.gameApps.collectAsState()
        val cached by produceState(0L, cacheChanges, gameApps) {
            // Not while the list of games may not have been read yet
            if (gameApps.isNotEmpty()) runCatching { files.prune(gameApps.mapTo(HashSet()) { it.id }) }
            value = runCatching { files.cachedBytes() }.getOrDefault(0L)
        }
        PreferenceCategory(title = stringResource(R.string.games_cache_title)) {
            ListItem(
                content = { Text(stringResource(R.string.games_cache_used, size(cached), size(GameFiles.MAX_TOTAL_BYTES))) },
                supportingContent = { Text(stringResource(R.string.games_cache_description)) },
                trailingContent = ListItemContent.Custom {
                    IconButton(
                        onClick = {
                            scope.launch {
                                runCatching { files.clear() }.onFailure { Timber.w(it, "Couldn't clear the game cache") }
                                cacheChanges++
                            }
                        },
                        enabled = cached > 0,
                    ) {
                        Icon(CompoundIcons.Delete(), contentDescription = stringResource(R.string.games_clear))
                    }
                },
            )
        }
        HavenAppPromptsHost(prompts)
    }

    @Composable
    private fun StoredGameRow(game: StoredGame, onClear: () -> Unit) {
        val context = LocalContext.current
        val left = stringResource(R.string.games_room_left)
        val room by produceState<String?>(null, game.place) {
            value = (game.place as? GameSaves.Room)?.let { games.room(it.roomId)?.name ?: left }
        }
        val kept = listOfNotNull(
            room?.let { stringResource(R.string.games_data_in, it) },
            when {
                game.saveInFile -> stringResource(R.string.games_stored_save_file)
                game.saveBytes > 0 -> stringResource(R.string.games_stored_save, Formatter.formatShortFileSize(context, game.saveBytes.toLong()))
                else -> null
            },
            movesText(game),
        )
        ListItem(
            content = { Text(game.name ?: stringResource(R.string.games_unknown), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text(kept.joinToString(", ")) },
            trailingContent = ListItemContent.Custom {
                IconButton(onClick = onClear) {
                    Icon(CompoundIcons.Delete(), contentDescription = stringResource(R.string.games_clear), tint = ElementTheme.colors.iconCriticalPrimary)
                }
            },
        )
    }
}
