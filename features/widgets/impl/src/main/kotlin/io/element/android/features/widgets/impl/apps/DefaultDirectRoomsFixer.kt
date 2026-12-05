/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import android.content.Context
import android.net.Uri
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.widgets.api.DirectRoomsFixer
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.room.CurrentUserMembership
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean

@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class DefaultDirectRoomsFixer(
    @ApplicationContext context: Context,
    private val matrixClient: MatrixClient,
    private val http: HavenHttp,
) : DirectRoomsFixer {
    private val preferences = context.getSharedPreferences("haven_direct_rooms", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val running = AtomicBoolean(false)
    private val me get() = matrixClient.sessionId.value

    /** The rooms already checked, so each is only checked once: one the user takes out of their direct chats stays out. */
    private val checkedKey get() = "checked|$me"

    @OptIn(FlowPreview::class)
    override suspend fun run() {
        if (!running.compareAndSet(false, true)) return
        // Each time the user is in more (or fewer) rooms, once the list has settled: at the start too
        matrixClient.roomListService.allRooms.summaries
            .map { rooms -> rooms.count { it.info.currentUserMembership == CurrentUserMembership.JOINED } }
            .distinctUntilChanged()
            .debounce(DEBOUNCE_MS)
            .collect { check() }
    }

    private suspend fun check() = mutex.withLock {
        try {
            fix()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Couldn't check for direct chats that aren't listed as such")
        }
    }

    private suspend fun fix() {
        val listed = listedRooms(readDirect())
        val checked = preferences.getStringSet(checkedKey, emptySet()).orEmpty().toMutableSet()
        val found = HashMap<String, String>()
        for ((roomId, member) in myMemberships()) {
            if (roomId in listed || roomId in checked) continue
            inviterIfDirect(member)?.let { inviter ->
                // Only while the one who invited them is still there: else it's no one's direct chat any more
                if (membershipOf(roomId, inviter) == "join") found[roomId] = inviter
            }
            checked += roomId
        }
        if (found.isNotEmpty()) {
            // Read again just before writing, to add to what's there now
            val direct = readDirect()
            val nowListed = listedRooms(direct)
            found.filterKeys { it !in nowListed }.forEach { (roomId, inviter) ->
                val rooms = direct.optJSONArray(inviter) ?: JSONArray().also { direct.put(inviter, it) }
                rooms.put(roomId)
                Timber.i("Listing %s as a direct chat with %s: its invite was one", roomId, inviter)
            }
            matrixClient.setAccountData(DIRECT, direct.toString()).getOrThrow()
        }
        preferences.edit().putStringSet(checkedKey, checked).apply()
    }

    private suspend fun readDirect(): JSONObject =
        matrixClient.getAccountData(DIRECT).getOrThrow()?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()

    private fun listedRooms(direct: JSONObject): Set<String> = buildSet {
        direct.keys().forEach { user ->
            val rooms = direct.optJSONArray(user) ?: return@forEach
            (0 until rooms.length()).forEach { i -> (rooms.opt(i) as? String)?.let(::add) }
        }
    }

    /** The user's own member event in each room they're in: one sliding sync request for all of them. */
    private suspend fun myMemberships(): Map<String, JSONObject> {
        val list = JSONObject()
            .put("ranges", JSONArray().put(JSONArray().put(0).put(MAX_ROOMS)))
            .put("timeline_limit", 0)
            .put("required_state", JSONArray().put(JSONArray().put(MEMBER).put("\$ME")))
            .put("filters", JSONObject().put("is_invite", false))
        val body = JSONObject().put("conn_id", "haven-direct-rooms").put("lists", JSONObject().put("rooms", list))
        val rooms = http.call("POST", "/_matrix/client/unstable/org.matrix.simplified_msc3575/sync?timeout=0", body).optJSONObject("rooms")
            ?: return emptyMap()
        return rooms.keys().asSequence().mapNotNull { roomId ->
            val state = rooms.optJSONObject(roomId)?.optJSONArray("required_state") ?: return@mapNotNull null
            (0 until state.length()).asSequence().mapNotNull(state::optJSONObject)
                .firstOrNull { it.optString("type") == MEMBER && it.optString("state_key") == me }
                ?.let { roomId to it }
        }.toMap()
    }

    /** Who invited the user, when they joined from an invite marked as a direct chat. */
    private fun inviterIfDirect(member: JSONObject): String? {
        if (member.optJSONObject("content")?.optString("membership") != "join") return null
        val unsigned = member.optJSONObject("unsigned") ?: return null
        val previous = unsigned.optJSONObject("prev_content") ?: return null
        if (previous.optString("membership") != "invite" || previous.opt("is_direct") != true) return null
        return (unsigned.opt("prev_sender") as? String)?.takeIf { it.startsWith("@") && it != me }
    }

    private suspend fun membershipOf(roomId: String, userId: String): String? = runCatching {
        http.call("GET", "/_matrix/client/v3/rooms/${Uri.encode(roomId)}/state/$MEMBER/${Uri.encode(userId)}").optString("membership")
    }.getOrNull()

    private companion object {
        const val DIRECT = "m.direct"
        const val MEMBER = "m.room.member"
        const val MAX_ROOMS = 4999
        const val DEBOUNCE_MS = 5_000L
    }
}
