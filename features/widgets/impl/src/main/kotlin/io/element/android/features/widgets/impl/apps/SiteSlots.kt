/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import org.json.JSONArray
import org.json.JSONObject

/**
 * Haven: which of the places bundled widgets keep things in is each Matrix account's. They're numbered, as a widget's
 * address says which it is, and the sites it connects to are told its address: a number says nothing of the account.
 *
 * A place that was an account's isn't given to another until it has been emptied. So is the first one to start with: before
 * accounts had their own, all of them used it, and whose the things there are can't be told.
 */
internal class SiteSlots private constructor(
    private val users: MutableMap<Int, String>,
    private val leaving: MutableSet<Int>,
) {
    /** The places to empty. */
    val toEmpty: Set<Int> get() = leaving.toSet()

    /** [userId]'s place: the one it has, or a free one. */
    fun slotFor(userId: String): Int {
        users.entries.firstOrNull { it.value == userId }?.let { return it.key }
        val slot = generateSequence(FIRST) { it + 1 }.first { it !in users && it !in leaving }
        users[slot] = userId
        return slot
    }

    /** Has the places of accounts that aren't in [userIds] emptied. */
    fun keepOnly(userIds: Set<String>) {
        users.filterValues { it !in userIds }.keys.toList().forEach {
            users -= it
            leaving += it
        }
    }

    fun emptied(slot: Int) {
        leaving -= slot
    }

    fun toJson(): String = JSONObject()
        .put("users", JSONObject().also { json -> users.forEach { (slot, user) -> json.put(slot.toString(), user) } })
        .put("leaving", JSONArray(leaving.toList()))
        .toString()

    companion object {
        private const val FIRST = 0

        /** [json] is null when nothing has been kept yet. */
        fun from(json: String?): SiteSlots {
            if (json == null) return SiteSlots(mutableMapOf(), mutableSetOf(FIRST))
            val kept = JSONObject(json)
            val users = kept.getJSONObject("users")
            val leaving = kept.getJSONArray("leaving")
            return SiteSlots(
                users = users.keys().asSequence().associate { it.toInt() to users.getString(it) }.toMutableMap(),
                leaving = (0 until leaving.length()).map(leaving::getInt).toMutableSet(),
            )
        }
    }
}
