/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.api.roomlist

import io.element.android.libraries.matrix.api.core.RoomId

/**
 * Haven: the rooms matching [searchQuery] by name, or by one of their addresses like in Haven Desktop.
 *
 * The SDK's filters don't look at addresses, so they're looked up in the rooms the app has already loaded.
 */
fun RoomListService.roomSearchFilter(searchQuery: String): RoomListFilter {
    val byName = RoomListFilter.NormalizedMatchRoomName(searchQuery)
    val byAddress = roomsWithAddress(searchQuery.trim())
    return if (byAddress.isEmpty()) byName else RoomListFilter.any(byName, RoomListFilter.Identifiers(byAddress))
}

/**
 * The rooms with an address containing [query]. The address' server only counts once the query has a ":", or searching for
 * "org", say, would find every room on matrix.org.
 */
private fun RoomListService.roomsWithAddress(query: String): List<RoomId> {
    if (query.isEmpty()) return emptyList()
    return allRooms.summaries.replayCache.lastOrNull().orEmpty()
        .filter { room ->
            room.info.aliases.any { alias ->
                val searched = if (':' in query) alias.value else alias.value.substringBefore(':')
                searched.contains(query, ignoreCase = true)
            }
        }
        .map { it.roomId }
}
