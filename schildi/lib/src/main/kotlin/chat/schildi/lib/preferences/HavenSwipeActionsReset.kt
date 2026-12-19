/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package chat.schildi.lib.preferences

/** Haven: a swipe set to View source goes back to its default when View source is turned off. */
object HavenSwipeActionsReset {
    suspend fun onViewSourceTurnedOff(store: ScPreferencesStore) {
        for (pref in listOf(ScPrefs.HAVEN_SWIPE_RIGHT_ACTION, ScPrefs.HAVEN_SWIPE_LEFT_ACTION)) {
            if (store.getSetting(pref) == ScPrefs.SwipeAction.VIEW_SOURCE) store.setSetting(pref, pref.defaultValue)
        }
    }
}
