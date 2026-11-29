/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.api

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Haven: the file types of a webxdc game (Haven Desktop's list). */
val WEBXDC_MIMETYPES = setOf("application/x-webxdc", "application/vnd.webxdc+zip", "application/webxdc+zip")

/** Haven: whether a file message is a webxdc game, by its type or name, like Haven Desktop's isWebxdcFile. */
fun isWebxdcFile(filename: String?, mimeType: String?): Boolean {
    if (mimeType != null && mimeType.lowercase() in WEBXDC_MIMETYPES) return true
    return filename?.trim()?.endsWith(".xdc", ignoreCase = true) == true
}

/** Haven: the file types of a Flash movie (Haven Desktop's list). */
val FLASH_MIMETYPES = setOf("application/x-shockwave-flash", "application/vnd.adobe.flash.movie")

/** Haven: whether a file message is a Flash movie (.swf), like Haven Desktop's isFlashFile. */
fun isFlashFile(filename: String?, mimeType: String?): Boolean {
    if (mimeType != null && mimeType.lowercase() in FLASH_MIMETYPES) return true
    return filename?.trim()?.endsWith(".swf", ignoreCase = true) == true
}

/** Haven: whether this build plays Flash games: it has Ruffle, the Flash player (HAVEN_RUFFLE). */
val hasFlashPlayer: Boolean get() = BuildConfig.HAS_RUFFLE

/** Haven: whether a file message is a game Haven plays: a webxdc game, or Flash when the build has Ruffle (Desktop's isGameFile). */
fun isGameFile(filename: String?, mimeType: String?): Boolean =
    isWebxdcFile(filename, mimeType) || (hasFlashPlayer && isFlashFile(filename, mimeType))

/** A game's id: the same for everyone (and on Haven Desktop, its webxdcGameId), and safe as a host name. */
fun webxdcGameId(roomId: String, eventId: String): String =
    MessageDigest.getInstance("SHA-256").digest("$roomId|$eventId".toByteArray()).copyOf(16).joinToString("") { "%02x".format(it) }

/** A game's name when its manifest doesn't give one: its file's name, like Desktop's fallbackName. */
fun webxdcFallbackName(filename: String): String? = filename.replace(WEBXDC_EXTENSION, "").trim().ifEmpty { null }

private val WEBXDC_EXTENSION = Regex("\\.(xdc|swf)$", RegexOption.IGNORE_CASE)

/** Games this small are read whole for their name and icon before they're played (Desktop's COVER_READ_MAX_SIZE). */
const val WEBXDC_COVER_READ_MAX_SIZE = 5L * 1024 * 1024

/** Largest manifest or icon read for a cover. */
private const val COVER_FILE_MAX_SIZE = 2L * 1024 * 1024

/** What a game shows before it's played: its name and icon, from its manifest and icon file. */
class WebxdcCover(val name: String?, val icon: ByteArray?)

/**
 * Reads a game file's name and icon, like Desktop's readWebxdcCover: each at the top of the zip, or in the one folder
 * the game's files are in. Null for a file that isn't a zip.
 */
fun readWebxdcCover(file: File): WebxdcCover? {
    val zip = runCatching { ZipFile(file) }.getOrNull() ?: return null
    return zip.use {
        val entries = zip.entries().toList().filter { !it.isDirectory }
        fun find(vararg names: String) = names.firstNotNullOfOrNull { name ->
            entries.firstOrNull { it.name == name } ?: entries.firstOrNull { Regex("^[^/]+/${Regex.escape(name)}$").matches(it.name) }
        }
        fun read(name: String) = find(name)?.takeIf { it.size <= COVER_FILE_MAX_SIZE }?.let { entry ->
            runCatching { zip.getInputStream(entry).use { input -> input.readBytes() } }.getOrNull()
        }
        val name = read("manifest.toml")?.let { parseManifestName(it.decodeToString()) }
        val icon = find("icon.png", "icon.jpg")?.name?.substringAfterLast('/')?.let(::read)
        WebxdcCover(name, icon)
    }
}

/** The manifest's top-level `name`, like Desktop's parseWebxdcManifest. */
fun parseManifestName(text: String): String? {
    for (line in text.lines()) {
        if (line.trimStart().startsWith("[")) break
        val match = MANIFEST_LINE.matchEntire(line) ?: continue
        if (match.groupValues[1] != "name") continue
        val value = match.groups[2]?.value?.let(::unescapeToml) ?: match.groups[3]?.value ?: continue
        return value.trim().ifEmpty { null }
    }
    return null
}

private val MANIFEST_LINE = Regex("""^\s*([A-Za-z_]+)\s*=\s*(?:"((?:[^"\\]|\\.)*)"|'([^']*)')\s*(?:#.*)?$""")

private fun unescapeToml(value: String): String = Regex("""\\(u[0-9a-fA-F]{4}|U[0-9a-fA-F]{8}|.)""").replace(value) { m ->
    val escape = m.groupValues[1]
    when {
        escape[0] == 'u' || escape[0] == 'U' -> String(Character.toChars(escape.substring(1).toInt(16)))
        else -> when (escape) {
            "n" -> "\n"
            "t" -> "\t"
            "r" -> "\r"
            "b" -> "\b"
            "f" -> "\u000c"
            else -> escape
        }
    }
}

/** A game's icon, small, as a data: URL (what Haven Desktop keeps in an Apps entry), or null when it isn't an image. */
fun webxdcIconDataUrl(icon: ByteArray): String? {
    val bitmap = BitmapFactory.decodeByteArray(icon, 0, icon.size) ?: return null
    val scaled = Bitmap.createScaledBitmap(bitmap, APP_ICON_SIZE, APP_ICON_SIZE, true)
    val out = ByteArrayOutputStream()
    scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
    return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
}

private const val APP_ICON_SIZE = 64
