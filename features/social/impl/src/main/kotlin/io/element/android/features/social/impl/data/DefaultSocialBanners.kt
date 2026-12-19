/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.social.api.SocialBanners
import io.element.android.features.social.impl.msc.Msc4501
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.room.CurrentUserMembership
import io.element.android.libraries.matrix.api.room.havenStateEventRawResult
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
@Inject
class DefaultSocialBanners(
    private val matrixClient: MatrixClient,
    private val httpApi: SocialHttpApi,
    private val repository: SocialRepository,
) : SocialBanners {
    // Empty string: looked up, and there's none
    private val rooms = ConcurrentHashMap<RoomId, String>()
    private val users = ConcurrentHashMap<UserId, String>()

    override fun cachedRoomBanner(roomId: RoomId): String? = rooms[roomId]?.ifEmpty { null }

    override fun cachedUserBanner(userId: UserId): String? = users[userId]?.ifEmpty { null }

    override fun knowsRoomBanner(roomId: RoomId): Boolean = rooms.containsKey(roomId)

    override fun knowsUserBanner(userId: UserId): Boolean = users.containsKey(userId)

    override suspend fun roomBanner(roomId: RoomId): String? {
        val joined = matrixClient.getRoom(roomId)?.use { room ->
            if (room.info().currentUserMembership != CurrentUserMembership.JOINED) return@use null
            // The room's state, else (sliding sync doesn't sync banners) the event alone from the server
            room.havenStateEventRawResult(Msc4501.ROOM_BANNER, "").map { it?.let(::contentOf) }
        }
        // Rooms the user isn't in: from the server, which allows it for world-readable rooms
        val content = joined ?: httpApi.getStateEventContent(roomId.value, Msc4501.ROOM_BANNER, "")
            .recoverCatching { if (it is SocialHttpException && it.statusCode == 404) null else throw it }
        // Unknown when it couldn't be read: keep what was found before
        val result = content.getOrElse { return cachedRoomBanner(roomId) }
        val url = result?.optString("url")?.takeIf { it.startsWith("mxc://") }
        rooms[roomId] = url.orEmpty()
        return url
    }

    override suspend fun userBanner(userId: UserId): String? {
        val profile = httpApi.getProfile(userId.value).getOrNull()
        val url = profile?.optString(PROFILE_BANNER_KEY)?.takeIf { it.startsWith("mxc://") }
            ?: repository.getProfileRoomLink(userId.value).getOrNull()?.let { link -> roomBanner(link.roomId) }
        if (url != null || profile != null) users[userId] = url.orEmpty()
        return url ?: if (profile == null) cachedUserBanner(userId) else null
    }

    private fun contentOf(eventJson: String): JSONObject? = runCatching { JSONObject(eventJson) }.getOrNull()
        ?.let { event -> event.optJSONObject("content") ?: event }

    private companion object {
        /** MSC4427's profile banner field (unstable prefix, as Haven Desktop uses it). */
        const val PROFILE_BANNER_KEY = "chat.commet.profile_banner"
    }
}
