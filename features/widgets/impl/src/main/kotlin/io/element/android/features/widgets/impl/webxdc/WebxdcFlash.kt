/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.IOException

/*
 * Haven: Flash games (.swf files) shared in rooms, played with Ruffle (https://ruffle.rs) when the build has it
 * (HAVEN_RUFFLE, see the plugins' extension/Ruffle.kt), like Haven Desktop's (its utils/flash.ts).
 *
 * A Flash game plays like a webxdc game, in the same sandbox, with the same cartridge, saves and Apps entry: it's
 * packaged as one here, from the movie, Ruffle's files (in the app's assets, under ruffle/), and a page that starts
 * Ruffle on the movie. Ruffle keeps a game's saves (Flash "shared objects") in localStorage, which the sandbox keeps as
 * the player's save. Ruffle only writes them when the game asks or the page is left, so the page also has it write
 * them when Haven saves, and every 10 seconds.
 */

/** The movie's name in its package. Fixed, as Ruffle names the game's saves after it. */
private const val MOVIE = "movie.swf"

/** How often Ruffle is asked to write the game's saves, for games that don't ask it themselves. */
private const val SAVE_EVERY_MS = 10_000

/** Where Ruffle is in the app's assets. */
private const val RUFFLE_ASSETS = "ruffle"

/** Thrown when Ruffle itself couldn't be loaded, as opposed to the movie being no good. */
class FlashPlayerException(message: String) : Exception(message)

/**
 * Packages a Flash movie with Ruffle, to play like a webxdc game. Throws [WebxdcArchiveException] for a file that isn't a
 * Flash movie, and [FlashPlayerException] when Ruffle couldn't be loaded.
 */
internal fun readFlashArchive(context: Context, file: File, name: String): WebxdcArchive {
    if (file.length() > WEBXDC_MAX_ARCHIVE_SIZE) throw WebxdcArchiveException("too large")
    val movie = file.readBytes()
    // "FWS", "CWS" or "ZWS": uncompressed, zlib or LZMA.
    val signature = movie.copyOf(minOf(3, movie.size)).decodeToString()
    if (signature !in setOf("FWS", "CWS", "ZWS")) throw WebxdcArchiveException("not a Flash movie")

    val ruffleFiles = try {
        val manifest = context.assets.open("$RUFFLE_ASSETS/ruffle.json").use { it.readBytes().decodeToString() }
        val files = JSONObject(manifest).getJSONArray("files")
        (0 until files.length()).map { files.getString(it) }.toSet()
    } catch (e: IOException) {
        throw FlashPlayerException("no Ruffle in this build (${e.message})")
    } catch (e: org.json.JSONException) {
        throw FlashPlayerException("Ruffle's ruffle.json is no good (${e.message})")
    }
    return WebxdcArchive(
        saveKey = webxdcSaveKey(file),
        name = name,
        icon = null,
        iconMimeType = null,
        files = mapOf(
            "index.html" to playerPage(name).toByteArray(),
            MOVIE to movie,
        ),
        // Ruffle's files are big (two copies of the player, of which a device needs one): they're read as asked for.
        extraFile = { path -> if (path in ruffleFiles) context.assets.open("$RUFFLE_ASSETS/$path") else null },
    )
}

/** The page that plays the movie: Ruffle, with no way out to the internet (Desktop's). */
private fun playerPage(title: String): String {
    val config = JSONObject()
        .put("publicPath", "./")
        .put("polyfills", false)
        .put("autoplay", "on")
        .put("unmuteOverlay", "hidden")
        .put("splashScreen", false)
        .put("letterbox", "on")
        .put("allowNetworking", "none")
        .put("openUrlMode", "deny")
        .put("allowScriptAccess", false)
        .put("warnOnUnsupportedContent", false)
        .put("showSwfDownload", false)
        .put("contextMenu", "rightClickOnly")
        .put("logLevel", "warn")
    val escaped = title.replace(Regex("[<>&\"]")) { "&#${it.value[0].code};" }
    val script = { text: String -> text.replace("<", "\\u003c") }
    return """
        <!doctype html>
        <html>
        <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>$escaped</title>
        <style>
          html, body { margin: 0; height: 100%; background: #000; overflow: hidden; }
          #player, #player > * { width: 100%; height: 100%; display: block; }
        </style>
        </head>
        <body>
        <div id="player"></div>
        <script>window.RufflePlayer = { config: ${script(config.toString())} };</script>
        <script src="ruffle.js"></script>
        <script>
          window.addEventListener("load", function () {
            var player = window.RufflePlayer.newest().createPlayer();
            document.getElementById("player").appendChild(player);
            (player.ruffle ? player.ruffle() : player).load({ url: ${JSONObject.quote(MOVIE)} });
          });
          // Ruffle writes a game's saves when the game asks, and when the page is left. Many games never
          // ask, so it's also told the page is being left when Haven wants the save, and every little while.
          function writeSaves() { window.dispatchEvent(new Event("pagehide")); }
          window.addEventListener("xdc-save", writeSaves);
          setInterval(writeSaves, $SAVE_EVERY_MS);
        </script>
        </body>
        </html>
    """.trimIndent() + "\n"
}
