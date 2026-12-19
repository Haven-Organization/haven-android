/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import android.content.Context
import android.util.Base64
import io.element.android.features.social.api.GameApp
import io.element.android.features.social.api.GameSource
import io.element.android.features.social.api.WidgetApp
import io.element.android.features.social.api.bundledSiteHost
import io.element.android.features.social.api.widgetTemplate
import org.json.JSONObject
import timber.log.Timber
import java.io.FileNotFoundException
import java.io.IOException
import java.net.URLDecoder
import java.security.MessageDigest

/** The folder of the app's assets with the bundled apps: bundled.json, and the files it names. */
internal const val BUNDLED_APPS_ASSETS = "haven_apps"

/**
 * Haven: the widgets and games everyone gets with the app, like Haven Desktop's `haven.apps.bundled` (its bundledApps.ts),
 * in the same format. See docs/haven-bundled-apps.md.
 */
internal class BundledApps(val widgets: List<WidgetApp>, val games: List<GameApp>) {
    companion object {
        fun read(context: Context): BundledApps = try {
            val text = context.assets.open("$BUNDLED_APPS_ASSETS/bundled.json").use { it.readBytes().decodeToString() }
            val bundled = parse(JSONObject(text)) { path -> context.assets.open("$BUNDLED_APPS_ASSETS/$path").use { it.readBytes() } }
            BundledApps(bundled.widgets, bundled.games.map { it.withSaveKey(context) })
        } catch (_: FileNotFoundException) {
            BundledApps(emptyList(), emptyList())
        } catch (e: Exception) {
            Timber.w(e, "Couldn't read the bundled apps")
            BundledApps(emptyList(), emptyList())
        }

        /** [this] with a hash of its file, for a game in the assets: what says which of the user's games is the same one. */
        private fun GameApp.withSaveKey(context: Context): GameApp {
            val path = (source as? GameSource.Web)?.url?.takeIf(::isAsset) ?: return this
            return try {
                val digest = MessageDigest.getInstance("SHA-256")
                context.assets.open("$BUNDLED_APPS_ASSETS/$path").use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                    }
                }
                copy(saveKey = digest.digest().copyOf(16).joinToString("") { "%02x".format(it) })
            } catch (e: IOException) {
                Timber.w(e, "Couldn't read a bundled game")
                this
            }
        }

        fun parse(json: JSONObject, readAsset: (String) -> ByteArray): BundledApps {
            val entries = json.optJSONArray("bundled") ?: return BundledApps(emptyList(), emptyList())
            val ids = HashSet<String>()
            val widgets = ArrayList<WidgetApp>()
            val games = ArrayList<GameApp>()
            for (i in 0 until entries.length()) {
                val e = entries.optJSONObject(i)
                val id = e?.text("id")
                val game = if (id != null && e.opt("type") == "game") game(id, e, readAsset) else null
                val widget = if (id != null && e.opt("type") == "widget") widget(id, e, readAsset) else null
                if (id == null || game == null && widget == null || !ids.add(id)) {
                    Timber.w("Ignoring entry %d of the bundled apps, which isn't a widget or game", i)
                    continue
                }
                game?.let { games += it }
                widget?.let { widgets += it }
            }
            return BundledApps(widgets, games)
        }

        private fun JSONObject.text(key: String): String? = (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }

        private fun isWeb(url: String) = url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)

        /** Whether it's a path in the assets: not a URL, nor a way out of the folder. */
        private fun isAsset(url: String) = !Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(url) && !url.startsWith("/") && ".." !in url.split('/')

        private fun game(id: String, e: JSONObject, readAsset: (String) -> ByteArray): GameApp? {
            val name = e.text("name") ?: return null
            val url = e.text("url") ?: return null
            val path = url.substringBefore('?').substringBefore('#')
            val source = when {
                url.startsWith("mxc://") -> GameSource.Mxc(url)
                isWeb(url) || isAsset(url) -> GameSource.Web(url)
                else -> return null
            }
            return GameApp(
                id = "bundled:$id",
                name = name,
                source = source,
                icon = e.text("icon")?.let { icon(it, readAsset) },
                flash = e.opt("flash") as? Boolean ?: path.endsWith(".swf", ignoreCase = true),
                fileName = if (source is GameSource.Web) decoded(path.substringAfterLast('/')).takeIf { it.isNotEmpty() } else null,
                bundled = true,
            )
        }

        private fun decoded(value: String) = runCatching { URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }.getOrDefault(value)

        private fun icon(url: String, readAsset: (String) -> ByteArray): String? = when {
            url.startsWith("mxc://") || isWeb(url) -> url
            isAsset(url) -> runCatching {
                val type = if (url.endsWith(".png", ignoreCase = true)) "png" else "jpeg"
                "data:image/$type;base64," + Base64.encodeToString(readAsset(url), Base64.NO_WRAP)
            }.onFailure { Timber.w(it, "Couldn't read a bundled app's icon") }.getOrNull()
            else -> null
        }

        private fun widget(id: String, e: JSONObject, readAsset: (String) -> ByteArray): WidgetApp? {
            val name = e.text("name") ?: return null
            val given = e.text("url") ?: return null
            val site = when {
                isWeb(given) -> null
                isAsset(given) -> assetSite(id, given, readAsset) ?: return null
                else -> return null
            }
            val url = site?.second ?: given
            val content = JSONObject()
                .put("type", e.text("widget_type") ?: "m.custom")
                .put("url", widgetTemplate(url))
                .put("name", name)
            e.optJSONObject("data")?.let { content.put("data", it) }
            e.text("avatar")?.let { content.put("avatar_url", it) }
            // What's asked of the phone for a site is only for https
            val isHttps = url.startsWith("https://", ignoreCase = true)
            return WidgetApp(
                id = "bundled:$id",
                contentJson = content.toString(),
                bundled = true,
                sharedMemory = isHttps && e.opt("shared_memory") == true,
                microphone = isHttps && e.opt("microphone") == true,
                worldRelay = isHttps && e.opt("world_relay") == true,
                assetRoot = site?.first?.let { "$BUNDLED_APPS_ASSETS/$it".trimEnd('/') },
                copyOf = if (site == null) emptyList() else hostedPages(e),
            )
        }

        /** The bridges' own pages a bridge widget in the app is a copy of: those of the bridges its config signs in to. */
        private fun hostedPages(e: JSONObject): List<String> {
            val bridges = e.optJSONObject("export")?.optJSONObject("config")?.optJSONArray("bridges") ?: return emptyList()
            return (0 until bridges.length())
                .mapNotNull { bridges.optJSONObject(it)?.text("url") }
                .filter { it.startsWith("https://", ignoreCase = true) }
                .map { it.trimEnd('/') + "/widget" }
                .distinct()
        }

        /**
         * For a widget whose site is in the app, such as `bridges/fediverse/index.html?user=...`: its folder, and the URL
         * it's opened at, on a host of its own. Null if the file isn't there, or [id] can't name a host.
         */
        private fun assetSite(id: String, url: String, readAsset: (String) -> ByteArray): Pair<String, String>? {
            if (!Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$").matches(id)) {
                Timber.w("The bundled widget %s has its site in the app, so its id must be a host name's part (a-z, 0-9, -)", id)
                return null
            }
            val path = url.substringBefore('?').substringBefore('#')
            if (runCatching { readAsset(path) }.isFailure) {
                Timber.w("The bundled widget %s's page isn't in the app", id)
                return null
            }
            val folder = path.substringBeforeLast('/', "")
            return folder to "https://${bundledSiteHost(id)}/" + url.removePrefix(if (folder.isEmpty()) "" else "$folder/")
        }
    }
}
