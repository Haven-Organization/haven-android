/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.ui.notifications

import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.notification.NotificationContent
import io.element.android.libraries.matrix.api.notification.NotificationData
import io.element.android.libraries.matrix.api.permalink.PermalinkParser
import io.element.android.libraries.matrix.api.room.RoomMembershipState
import io.element.android.libraries.matrix.api.timeline.item.event.EmoteMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.GalleryMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.LocationMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.MessageTypeWithAttachment
import io.element.android.libraries.matrix.api.timeline.item.event.NoticeMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.OtherMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.TextMessageType
import io.element.android.libraries.matrix.ui.messages.toPlainText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.coroutines.flow.first
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONObject
import timber.log.Timber
import java.util.concurrent.TimeUnit

/** One of the user's notifications, as the server's notifications list has it, with names and text filled in when known. */
data class HavenNotification(
    val roomId: RoomId,
    val eventId: EventId,
    val timestamp: Long,
    /** Whether the user has read the room up to it. */
    val read: Boolean,
    /** Whether it mentions the user (or a keyword of theirs): its push rule highlights it. */
    val highlight: Boolean,
    val senderId: UserId?,
    val senderName: String?,
    val senderAvatarUrl: String?,
    val roomName: String?,
    val roomAvatarUrl: String?,
    val isDm: Boolean,
    /** What it says, or what it is, in a line; null when it couldn't be read (an encrypted message without its keys). */
    val text: String?,
    val kind: Kind,
) {
    enum class Kind { Message, Emote, Encrypted, Invite, Other }
}

/** Haven: [notification] as read once [read] (in its room, at or after it) is marked read. */
fun markedRead(notification: HavenNotification, read: HavenNotification): HavenNotification =
    if (notification.roomId == read.roomId && notification.timestamp <= read.timestamp) notification.copy(read = true) else notification

/** A page of notifications, and the token for the next (older) page, if there is one. */
data class HavenNotificationsPage(val notifications: List<HavenNotification>, val nextToken: String?)

/**
 * Haven: the user's notifications, from the server's notifications list (`GET /notifications`), which Haven Desktop's
 * notifications panel shows too. Each is then read like a push notification (see [NotificationData]), which decrypts it
 * and names its sender and room; the raw event stands in for any that can't be.
 */
@SingleIn(SessionScope::class)
@Inject
class HavenNotificationsStore(
    private val matrixClient: MatrixClient,
    private val permalinkParser: PermalinkParser,
    okHttpClient: OkHttpClient,
    private val sessionPreferencesStore: io.element.android.libraries.preferences.api.store.SessionPreferencesStore,
    private val notificationCleaner: io.element.android.libraries.push.api.notifications.NotificationCleaner,
) {
    // Its own client without the app's logging interceptor, so the access token can't end up in logs
    private val httpClient = okHttpClient.newBuilder()
        .apply { interceptors().clear() }
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** The newest page as last loaded, shown at once the next time the page opens, while it's loaded again. */
    @Volatile
    var latest: HavenNotificationsPage? = null
        private set

    /** Haven: what each Notifications page in the back stack showed, so Back returns to the same spot (see NotificationsView). */
    data class KeptView(val items: List<HavenNotification>, val nextToken: String?, val unreadOnly: Boolean, val pagesWithoutUnread: Int)

    val keptViews: MutableMap<String, KeptView> = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, KeptView>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, KeptView>?) = size > 4
        }
    )

    /**
     * The page of notifications after [from] (the newest without). Haven: reading the events as push notifications do
     * (decrypting them, naming senders) takes a while, so [onQuick] is first given the page as the server and the rooms
     * on the device tell it.
     */
    suspend fun load(from: String?, onQuick: (HavenNotificationsPage) -> Unit = {}): Result<HavenNotificationsPage> = withContext(Dispatchers.IO) {
        runCatching {
            val credentials = matrixClient.havenRawCredentials().getOrThrow()
            val url = buildString {
                append(credentials.homeserverUrl.trimEnd('/'))
                append("/_matrix/client/v3/notifications?limit=").append(PAGE_SIZE)
                if (from != null) append("&from=").append(Uri.encode(from))
            }
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${credentials.accessToken}")
                .build()
            val json = httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                JSONObject(response.body.string())
            }
            val raw = parse(json)
            if (from == null) roomInfos.clear()
            val next = (json.opt("next_token") as? String)?.takeIf(String::isNotEmpty)
            val quick = HavenNotificationsPage(raw.map { withRoom(it.notification) }, next)
            withContext(Dispatchers.Main) { onQuick(quick) }
            HavenNotificationsPage(resolve(raw, quick.notifications), next)
        }
            .onSuccess { if (from == null) latest = it }
            .onFailure { Timber.w(it, "Couldn't load the notifications") }
    }

    private class Raw(val notification: HavenNotification, val type: String)

    private fun parse(json: JSONObject): List<Raw> {
        val list = json.optJSONArray("notifications") ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val item = list.optJSONObject(i) ?: return@mapNotNull null
            val event = item.optJSONObject("event") ?: return@mapNotNull null
            val roomId = (item.opt("room_id") as? String)?.let { runCatching { RoomId(it) }.getOrNull() } ?: return@mapNotNull null
            val eventId = (event.opt("event_id") as? String)?.let { runCatching { EventId(it) }.getOrNull() } ?: return@mapNotNull null
            val type = event.optString("type")
            val content = event.optJSONObject("content")
            val senderId = (event.opt("sender") as? String)?.let { runCatching { UserId(it) }.getOrNull() }
            val (text, kind) = rawText(type, content, event.optString("state_key"))
            Raw(
                HavenNotification(
                    roomId = roomId,
                    eventId = eventId,
                    timestamp = item.optLong("ts").takeIf { it > 0 } ?: event.optLong("origin_server_ts"),
                    read = item.optBoolean("read", true),
                    highlight = isHighlight(item),
                    senderId = senderId,
                    senderName = null,
                    senderAvatarUrl = null,
                    roomName = null,
                    roomAvatarUrl = null,
                    isDm = false,
                    text = text,
                    kind = kind,
                ),
                type,
            )
        }
    }

    /** Whether a notification's push rule actions set the highlight tweak. */
    private fun isHighlight(item: JSONObject): Boolean {
        val actions = item.optJSONArray("actions") ?: return false
        return (0 until actions.length()).any { i ->
            val action = actions.optJSONObject(i) ?: return@any false
            action.optString("set_tweak") == "highlight" && action.opt("value") != false
        }
    }

    private fun rawText(type: String, content: JSONObject?, stateKey: String): Pair<String?, HavenNotification.Kind> = when (type) {
        "m.room.encrypted" -> null to HavenNotification.Kind.Encrypted
        "m.room.member" -> if (content?.optString("membership") == "invite" && stateKey.isNotEmpty()) {
            null to HavenNotification.Kind.Invite
        } else {
            null to HavenNotification.Kind.Other
        }
        else -> when (content?.optString("msgtype")) {
            "m.emote" -> (content.opt("body") as? String) to HavenNotification.Kind.Emote
            else -> ((content?.opt("body") as? String)?.takeIf(String::isNotBlank)) to HavenNotification.Kind.Message
        }
    }

    /**
     * Haven: marks [notification] read, with a read receipt on its event (public or private as set), which marks the
     * room's notifications before it read too. The room's shown push notifications go once it's read up to its newest.
     */
    suspend fun markRead(notification: HavenNotification): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val credentials = matrixClient.havenRawCredentials().getOrThrow()
            val type = receiptType()
            val url = credentials.homeserverUrl.trimEnd('/') +
                "/_matrix/client/v3/rooms/" + Uri.encode(notification.roomId.value) +
                "/receipt/" + type + "/" + Uri.encode(notification.eventId.value)
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${credentials.accessToken}")
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
            }
            val info = matrixClient.getRoom(notification.roomId)?.use { it.info() }
            if (info != null && info.numUnreadNotifications == 0L && info.numUnreadMentions == 0L) {
                notificationCleaner.clearMessagesForRoom(matrixClient.sessionId, notification.roomId)
            }
            latest = latest?.let { page -> page.copy(notifications = page.notifications.map { markedRead(it, notification) }) }
        }.onFailure { Timber.w(it, "Couldn't mark a notification read in ${notification.roomId}") }
    }

    /**
     * Haven: marks every room with unread notifications read, as the room list's Mark as read does, and those of
     * [notifications] too (any the room list doesn't count).
     */
    suspend fun markAllRead(notifications: List<HavenNotification>): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val receiptType = if (sessionPreferencesStore.isSendPublicReadReceiptsEnabled().first()) {
                io.element.android.libraries.matrix.api.timeline.ReceiptType.READ
            } else {
                io.element.android.libraries.matrix.api.timeline.ReceiptType.READ_PRIVATE
            }
            val unreadRooms = matrixClient.roomListService.allRooms.summaries.replayCache.lastOrNull().orEmpty()
                .filter { it.info.numUnreadNotifications > 0 || it.info.numUnreadMentions > 0 || it.info.isMarkedUnread }
                .map { it.roomId }
            val roomIds = (unreadRooms + notifications.filter { !it.read }.map { it.roomId }).distinct()
            var failures = 0
            for (roomId in roomIds) {
                notificationCleaner.clearMessagesForRoom(matrixClient.sessionId, roomId)
                val room = matrixClient.getRoom(roomId) ?: continue
                room.use {
                    it.setUnreadFlag(isUnread = false)
                    it.markAsRead(receiptType).onFailure { failures++ }
                }
            }
            if (failures > 0) error("$failures rooms not marked read")
            latest = latest?.let { page -> page.copy(notifications = page.notifications.map { it.copy(read = true) }) }
        }.onFailure { Timber.w(it, "Couldn't mark all notifications read") }
    }

    private suspend fun receiptType(): String =
        if (sessionPreferencesStore.isSendPublicReadReceiptsEnabled().first()) "m.read" else "m.read.private"

    /** [raw] with what reading them like push notifications tells; each that can't be read keeps its raw event's. */
    private suspend fun resolve(raw: List<Raw>, withRooms: List<HavenNotification>): List<HavenNotification> {
        if (raw.isEmpty()) return emptyList()
        val ids = raw.groupBy({ it.notification.roomId }, { it.notification.eventId })
        val resolved = matrixClient.notificationService.getNotifications(ids)
            .onFailure { Timber.w(it, "Couldn't read the notifications' events") }
            .getOrNull()
            .orEmpty()
        return raw.mapIndexed { index, item ->
            val data = resolved[item.notification.eventId]?.getOrNull() ?: return@mapIndexed withRooms[index]
            merge(item.notification, data)
        }
    }

    /** [notification] with its room's name and avatar, from the room on the device. */
    private suspend fun withRoom(notification: HavenNotification): HavenNotification {
        val info = roomInfos[notification.roomId]
            ?: matrixClient.getRoom(notification.roomId)?.use { it.info() }?.also { roomInfos[notification.roomId] = it }
            ?: return notification
        return notification.copy(roomName = info.name, roomAvatarUrl = info.avatarUrl, isDm = info.isDm)
    }

    private fun merge(notification: HavenNotification, data: NotificationData): HavenNotification {
        val sender = notification.senderId
        val (text, kind) = when (val content = data.content) {
            is NotificationContent.MessageLike.RoomMessage -> describe(content) to
                if (content.messageType is EmoteMessageType) HavenNotification.Kind.Emote else HavenNotification.Kind.Message
            is NotificationContent.MessageLike.Poll -> content.question to HavenNotification.Kind.Message
            is NotificationContent.MessageLike.RoomEncrypted -> null to HavenNotification.Kind.Encrypted
            is NotificationContent.Invite -> null to HavenNotification.Kind.Invite
            is NotificationContent.StateEvent.RoomMemberContent ->
                if (content.membershipState == RoomMembershipState.INVITE) null to HavenNotification.Kind.Invite else notification.text to notification.kind
            else -> notification.text to notification.kind
        }
        return notification.copy(
            senderName = sender?.let(data::getDisambiguatedDisplayName),
            senderAvatarUrl = data.senderAvatarUrl,
            roomName = data.roomDisplayName,
            roomAvatarUrl = data.roomAvatarUrl,
            isDm = data.isDm,
            text = text,
            kind = kind,
        )
    }

    private fun describe(content: NotificationContent.MessageLike.RoomMessage): String = when (val type = content.messageType) {
        is TextMessageType -> type.toPlainText(permalinkParser)
        is NoticeMessageType -> type.body
        is EmoteMessageType -> type.body
        is MessageTypeWithAttachment -> type.bestDescription
        is LocationMessageType -> type.body
        is GalleryMessageType -> type.body
        is OtherMessageType -> type.body
    }

    /** The rooms read for [withRoom], so each is read once a page. */
    private val roomInfos = java.util.concurrent.ConcurrentHashMap<RoomId, io.element.android.libraries.matrix.api.room.RoomInfo>()

    private companion object {
        const val PAGE_SIZE = 30
    }
}

/** The session's [HavenNotificationsStore]; null outside a session (and in previews). */
val LocalHavenNotificationsStore = staticCompositionLocalOf<HavenNotificationsStore?> { null }
