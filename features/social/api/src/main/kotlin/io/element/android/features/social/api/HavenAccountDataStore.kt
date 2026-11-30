/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.api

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
}
