/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.ui.externalhandle

import org.json.JSONObject

/**
 * Haven: a user's account on another network (a Fediverse handle, say), like Haven Desktop's: with its lab on, from
 * MSC4503's `external_handle`.
 */
data class ExternalHandle(
    /** The handle on the other network, e.g. `@alice@example.social`. */
    val handle: String,
    /** The network, e.g. `activitypub`. */
    val platform: String,
    /** The network's name, if given. */
    val platformName: String?,
    /** The network's icon (mxc://), if given. */
    val iconMxc: String?,
    /** Their profile on the other network (http or https only). */
    val url: String?,
    val source: Source,
) {
    enum class Source { MSC4503 }
}

/** Reading [ExternalHandle]s from profiles. */
object ExternalHandles {
    const val EXTERNAL_HANDLE_STABLE_KEY = "m.external_handle"
    const val EXTERNAL_HANDLE_UNSTABLE_KEY = "org.matrix.msc4503.external_handle"

    /** The handle in a global [profile]: with [msc4503Enabled] (the lab), its MSC4503 `external_handle`. */
    fun ofProfile(profile: JSONObject, msc4503Enabled: Boolean): ExternalHandle? =
        if (msc4503Enabled) msc4503Handle(profile) else null

    /** A profile's MSC4503 `external_handle`. */
    fun msc4503Handle(profile: JSONObject): ExternalHandle? {
        val raw = profile.opt(EXTERNAL_HANDLE_STABLE_KEY) as? JSONObject ?: profile.opt(EXTERNAL_HANDLE_UNSTABLE_KEY) as? JSONObject ?: return null
        val handle = raw.opt("handle") as? String ?: return null
        val protocol = raw.opt("protocol") as? JSONObject ?: return null
        val id = protocol.opt("id") as? String ?: return null
        return ExternalHandle(
            handle = handle,
            platform = id,
            platformName = protocol.opt("displayname") as? String,
            iconMxc = (protocol.opt("avatar_url") as? String)?.takeIf { it.startsWith("mxc://") },
            url = httpUri(raw.opt("url")),
            source = ExternalHandle.Source.MSC4503,
        )
    }

    /** A link to open: only http(s). */
    private fun httpUri(value: Any?): String? {
        val text = value as? String ?: return null
        val uri = runCatching { java.net.URI(text) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        return text.takeIf { (scheme == "https" || scheme == "http") && !uri.host.isNullOrEmpty() }
    }
}
