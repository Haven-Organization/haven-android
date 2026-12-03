/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.impl.room

import io.element.android.libraries.matrix.api.core.RoomId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.Client
import java.util.concurrent.TimeUnit

/**
 * Haven: some of a room's state from the server, the events of the types asked for alone, with a simplified sliding sync
 * request of its own. The room's full state (`/state`) can be enormous (a bridge's room with thousands of members) and
 * take minutes, or never arrive.
 */
class HavenRoomStateFetcher(
    private val innerClient: Client,
    okHttpClient: () -> OkHttpClient,
) {
    // Without the app's logging interceptor, so the access token can't end up in logs
    private val http by lazy {
        okHttpClient().newBuilder().apply { interceptors().clear() }.callTimeout(30, TimeUnit.SECONDS).build()
    }

    /** The raw JSON of [roomId]'s state events matching [state], pairs of event type and state key (`*` for any). */
    suspend fun fetch(roomId: RoomId, state: List<Pair<String, String>>): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val session = innerClient.session()
            val requiredState = JSONArray().apply { state.forEach { (type, key) -> put(JSONArray().put(type).put(key)) } }
            val body = JSONObject()
                .put("conn_id", CONN_ID)
                .put(
                    "room_subscriptions",
                    JSONObject().put(roomId.value, JSONObject().put("timeline_limit", 0).put("required_state", requiredState)),
                )
            val request = Request.Builder()
                .url(session.homeserverUrl.trimEnd('/') + "/_matrix/client/unstable/org.matrix.simplified_msc3575/sync?timeout=0")
                .header("Authorization", "Bearer ${session.accessToken}")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val json = http.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "HTTP ${response.code}" }
                JSONObject(response.body.string())
            }
            val events = json.optJSONObject("rooms")?.optJSONObject(roomId.value)?.optJSONArray("required_state") ?: JSONArray()
            (0 until events.length()).mapNotNull { i -> events.optJSONObject(i) }
                // Only what was asked for (a server may add the room's create event or the like)
                .filter { event -> state.any { (type, key) -> event.optString("type") == type && (key == "*" || event.optString("state_key") == key) } }
                .map { it.toString() }
        }
    }

    private companion object {
        const val CONN_ID = "haven-room-state"
    }
}
