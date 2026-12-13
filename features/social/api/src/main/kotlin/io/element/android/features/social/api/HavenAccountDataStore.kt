/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.api

import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/** Haven: reading and changing Haven's own account data, like Haven Desktop's accountData.ts. */
interface HavenAccountDataStore {
    /**
     * The content of [type] as this device knows it (synced, or written here and not synced back yet), or else from the
     * server. Null when it has never been set; fails when it's not known whether there is any.
     */
    suspend fun read(type: String): Result<JSONObject?>

    /**
     * Changes [type], one change at a time, each starting from what the server has, so nothing another device wrote is
     * lost. [change] returns the new content, or null to leave it as it is. Returns the content after it.
     */
    suspend fun change(type: String, change: (JSONObject?) -> JSONObject?): Result<JSONObject?>

    /**
     * Whether this device uses settings of its own instead of those shared with Haven Desktop, for the few where that
     * makes sense (Settings > Apps' switches, pinned apps, Social's feed filter and cross-posting). Their account data is
     * then read and changed on this device only, and the shared copy is left as it is.
     */
    val deviceOnly: StateFlow<Boolean>

    /** Like [read] and [change], but always the copy shared with Haven Desktop, even when this device uses its own. */
    suspend fun readShared(type: String): Result<JSONObject?>

    suspend fun changeShared(type: String, change: (JSONObject?) -> JSONObject?): Result<JSONObject?>

    /** Turning it on starts this device from a copy of the shared settings; turning it off goes back to the shared ones. */
    suspend fun setDeviceOnly(enabled: Boolean): Result<Unit>
}
