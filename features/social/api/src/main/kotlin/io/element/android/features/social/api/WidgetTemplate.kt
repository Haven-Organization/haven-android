/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.api

import java.net.URI
import java.security.MessageDigest

/*
 * Haven: the part of a widget's URL that's the same in every room, like Haven Desktop's widgetTemplate.ts. Copies of a
 * widget in many rooms differ only by the widget id some put in it.
 */

/** Widget types that only make sense in a room: the call they show is the room's. */
private val ROOM_ONLY_TYPES = setOf("jitsi", "m.jitsi", "m.call", "io.element.call")

/** A widget's URL without its widget id. Kept as text, as parsing it would encode its placeholders. */
fun widgetTemplate(url: String): String {
    val hash = url.indexOf('#').let { if (it >= 0) url.substring(it) else "" }
    val base = url.substring(0, url.length - hash.length)
    val queryAt = base.indexOf('?')
    if (queryAt < 0) return url
    val params = base.substring(queryAt + 1).split('&').filter { it.isNotEmpty() && it.substringBefore('=') != "widgetId" }
    return base.substring(0, queryAt) + (if (params.isEmpty()) "" else params.joinToString("&", prefix = "?")) + hash
}

/** Whether a widget's URL says which room it's in. */
fun widgetUsesRoomId(url: String): Boolean = "\$matrix_room_id" in url

/** Whether a widget of this type can't do without a room. */
fun widgetNeedsRoom(type: String?): Boolean = type in ROOM_ONLY_TYPES

/** The type a widget runs as without a room: some types of account widget are trusted with more. */
fun widgetTypeWithoutRoom(type: String?): String = type?.takeIf { it != "m.stickerpicker" } ?: "m.custom"

/** The site a widget is loaded from, such as "https://example.org", or null when its URL doesn't say. */
fun widgetOrigin(url: String?): String? {
    // Only what comes before the path: its placeholders aren't a valid URI.
    val start = Regex("^(https?)://([^/?#]+)", RegexOption.IGNORE_CASE).find(url ?: return null) ?: return null
    val uri = runCatching { URI(start.value.lowercase()) }.getOrNull() ?: return null
    val host = uri.host ?: return null
    val port = uri.port.takeIf { it != -1 && it != (if (uri.scheme == "https") 443 else 80) }
    return "${uri.scheme}://$host" + (port?.let { ":$it" } ?: "")
}

/** The page a widget is, without what its URL says after it: its site and path. Null when its URL doesn't say. */
internal fun widgetPage(url: String): String? {
    val origin = widgetOrigin(url) ?: return null
    val path = url.substringAfter("://").substringBefore('?').substringBefore('#').substringAfter('/', "").trimEnd('/')
    return "$origin/$path"
}

/** The id a widget is added under: the same for every copy of it. */
fun newWidgetAppId(url: String): String =
    "widget:" + MessageDigest.getInstance("SHA-256").digest(widgetTemplate(url).toByteArray()).copyOf(12).joinToString("") { "%02x".format(it) }

/** The id a game is added under. */
fun newGameAppId(saveKey: String): String = "game:$saveKey"
