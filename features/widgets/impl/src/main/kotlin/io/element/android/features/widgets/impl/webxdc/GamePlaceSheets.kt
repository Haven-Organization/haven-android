/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.stringResource
import io.element.android.features.social.api.AppPlace
import io.element.android.features.social.api.AppPlaceOption
import io.element.android.features.social.api.GameApp
import io.element.android.features.social.api.GameMoves
import io.element.android.features.social.api.GameSaves
import io.element.android.features.social.api.HavenAppPlaceSheet
import io.element.android.features.social.api.HavenAppPrompts
import io.element.android.features.widgets.impl.R
import timber.log.Timber

/** Something to do with the game, from a choice in a sheet here. */
internal typealias GameAction = suspend (HavenAppPrompts, GamePause) -> Unit

/** Haven: where a webxdc game keeps its moves, to choose, like Haven Desktop's GameMovesMenu. */
@Composable
internal fun GameMovesSheet(manager: GameManager, app: GameApp, onDismiss: () -> Unit, onChange: (GameAction) -> Unit) {
    val account = stringResource(R.string.games_my_account_single)
    val none = stringResource(R.string.games_none_single)
    val options by produceState<List<AppPlaceOption>?>(null, app) {
        val current = manager.movesOf(app)
        val places = runCatching { manager.movesPlaces(app) }
            .onFailure { Timber.w(it, "Couldn't list the places for a game's moves") }
            .getOrElse { listOf(GameMoves.Account, GameMoves.None) }
        value = places.map { place ->
            AppPlaceOption(
                key = place.toString(),
                label = when (place) {
                    GameMoves.Account -> account
                    GameMoves.None -> none
                    is GameMoves.Room -> manager.describe(place)
                },
                place = when (place) {
                    GameMoves.Account -> AppPlace.Account
                    GameMoves.None -> AppPlace.None
                    is GameMoves.Room -> AppPlace.Room(manager.room(place.roomId))
                },
                active = place == current,
                onSelect = { onChange { prompts, pause -> manager.switchMoves(app, place, prompts, pause) } },
            )
        }
    }
    HavenAppPlaceSheet(
        title = stringResource(R.string.games_moves_title),
        description = stringResource(R.string.games_moves_description),
        options = options,
        onChooseRoom = { onChange { prompts, pause -> manager.chooseRoomForMoves(app, prompts, pause) } },
        onDismiss = onDismiss,
    )
}

/** Haven: where a game's save is kept, to choose, like Haven Desktop's GameSavesMenu. */
@Composable
internal fun GameSavesSheet(manager: GameManager, app: GameApp, onDismiss: () -> Unit, onChange: (GameAction) -> Unit) {
    val noSaveYet = stringResource(R.string.games_no_save_yet, "%1\$s")
    val options by produceState<List<AppPlaceOption>?>(null, app) {
        val current = manager.savesOf(app)
        val places = runCatching { manager.savesPlaces(app) }
            .onFailure { Timber.w(it, "Couldn't list the places for a game's save") }
            .getOrElse { listOf(GameSaves.Account to true) }
        value = places.map { (place, hasSave) ->
            val label = manager.describe(place)
            AppPlaceOption(
                key = place.toString(),
                label = if (hasSave) label else noSaveYet.replace("%1\$s", label),
                place = when (place) {
                    GameSaves.Account -> AppPlace.Account
                    is GameSaves.Room -> AppPlace.Room(manager.room(place.roomId))
                },
                active = place == current,
                onSelect = { onChange { prompts, pause -> manager.switchSaves(app, place, prompts, pause) } },
            )
        }
    }
    HavenAppPlaceSheet(
        title = stringResource(R.string.games_save_title),
        description = stringResource(R.string.games_saves_description),
        options = options,
        onChooseRoom = { onChange { prompts, pause -> manager.chooseRoomForSaves(app, prompts, pause) } },
        onDismiss = onDismiss,
    )
}
