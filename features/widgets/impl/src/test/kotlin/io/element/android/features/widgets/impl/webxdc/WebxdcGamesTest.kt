/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import com.google.common.truth.Truth.assertThat
import io.element.android.features.widgets.api.isFlashFile
import io.element.android.features.widgets.api.isWebxdcFile
import io.element.android.features.widgets.api.parseManifestName
import io.element.android.features.widgets.api.readWebxdcCover
import io.element.android.features.widgets.api.webxdcFallbackName
import io.element.android.features.widgets.api.webxdcGameId
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Haven: webxdc and Flash games, played from a room's messages, as on Haven Desktop. */
@RunWith(RobolectricTestRunner::class)
class WebxdcGamesTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun zip(vararg files: Pair<String, String>): File = temporaryFolder.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { out ->
            files.forEach { (name, text) ->
                out.putNextEntry(ZipEntry(name))
                out.write(text.toByteArray())
                out.closeEntry()
            }
        }
    }

    @Test
    fun `games are recognised by their type or file name`() {
        assertThat(isWebxdcFile("chess.xdc", null)).isTrue()
        assertThat(isWebxdcFile(" Chess.XDC ", "application/octet-stream")).isTrue()
        assertThat(isWebxdcFile("chess", "application/vnd.webxdc+zip")).isTrue()
        assertThat(isWebxdcFile("chess.zip", "application/zip")).isFalse()
        assertThat(isFlashFile("turtle.swf", null)).isTrue()
        assertThat(isFlashFile("turtle", "application/x-shockwave-flash")).isTrue()
        assertThat(isFlashFile("turtle.xdc", null)).isFalse()
    }

    @Test
    fun `a game's id is the same for everyone, and can be a host name`() {
        val id = webxdcGameId("!room:server", "\$event")
        assertThat(id).isEqualTo(webxdcGameId("!room:server", "\$event"))
        assertThat(id).matches("[0-9a-f]{32}")
        assertThat(webxdcGameId("!room:server", "\$other")).isNotEqualTo(id)
        assertThat(webxdcFallbackName("Toss the Turtle.swf")).isEqualTo("Toss the Turtle")
        assertThat(webxdcFallbackName(".xdc")).isNull()
    }

    @Test
    fun `the manifest's name is its top-level one`() {
        assertThat(parseManifestName("name = \"Chess \\u2654\" # comment\n[section]\nname = \"no\"")).isEqualTo("Chess \u2654")
        assertThat(parseManifestName("[section]\nname = 'no'")).isNull()
        assertThat(parseManifestName("source_code_url = 'x'\nname = 'Literal \\n'")).isEqualTo("Literal \\n")
    }

    @Test
    fun `a game is unpacked, with its files in a folder of their own or not`() {
        val top = WebxdcArchive.read(zip("index.html" to "<p>", "manifest.toml" to "name = \"Top\"", "icon.png" to "png"))
        assertThat(top.name).isEqualTo("Top")
        assertThat(top.file("index.html")?.decodeToString()).isEqualTo("<p>")
        assertThat(top.iconMimeType).isEqualTo("image/png")

        val nested = WebxdcArchive.read(zip("game/index.html" to "<p>", "game/js/app.js" to "x", "readme.txt" to "outside"))
        assertThat(nested.file("index.html")).isNotNull()
        assertThat(nested.file("js/app.js")).isNotNull()
        assertThat(nested.file("readme.txt")).isNull()

        val cover = readWebxdcCover(zip("game/index.html" to "<p>", "game/manifest.toml" to "name = 'Nested'"))
        assertThat(cover?.name).isEqualTo("Nested")
    }

    @Test
    fun `files that aren't games, and paths out of the game, are refused`() {
        assertThrows(WebxdcArchiveException::class.java) { WebxdcArchive.read(zip("readme.txt" to "no page")) }
        assertThrows(WebxdcArchiveException::class.java) { WebxdcArchive.read(temporaryFolder.newFile().apply { writeText("not a zip") }) }
        assertThat(readWebxdcCover(temporaryFolder.newFile().apply { writeText("not a zip") })).isNull()

        val archive = WebxdcArchive.read(zip("index.html" to "<p>", "a/../../escape.js" to "x", "./dot.js" to "x"))
        assertThat(archive.file("a/../../escape.js")).isNull()
        assertThat(archive.file("./dot.js")).isNull()
    }

    @Test
    fun `only a Flash movie is played with Ruffle`() {
        val context = RuntimeEnvironment.getApplication()
        val notFlash = temporaryFolder.newFile().apply { writeText("<html>") }
        assertThrows(WebxdcArchiveException::class.java) { readFlashArchive(context, notFlash, "Fake") }
    }

    @Test
    fun `the same game file shares its save wherever it's posted`() {
        val one = zip("index.html" to "<p>")
        val copy = temporaryFolder.newFile().apply { writeBytes(one.readBytes()) }
        val other = zip("index.html" to "<b>")
        assertThat(WebxdcArchive.read(one).saveKey).isEqualTo(WebxdcArchive.read(copy).saveKey)
        assertThat(WebxdcArchive.read(other).saveKey).isNotEqualTo(WebxdcArchive.read(one).saveKey)
    }

    @Test
    fun `a game keeps moves if its own code sends updates`() {
        assertThat(WebxdcArchive.read(zip("index.html" to "<script>webxdc.sendUpdate({})</script>")).usesMoves).isTrue()
        // The webxdc.js a game comes with is replaced by Haven's own
        assertThat(WebxdcArchive.read(zip("index.html" to "<p>", "webxdc.js" to "sendUpdate")).usesMoves).isFalse()
        assertThat(WebxdcArchive.read(zip("index.html" to "<p>", "notes.txt" to "sendUpdate")).usesMoves).isFalse()
    }

    @Test
    fun `moves are kept as Haven Desktop keeps them, and given to the game in order`() = runTest {
        assertThat(keepMove(JSONObject().put("info", "no payload"))).isNull()
        val kept = keepMove(JSONObject().put("payload", JSONObject().put("move", "e4")).put("summary", "1. e4").put("other", "dropped"))!!
        assertThat(JSONObject(kept.getString("payload_json")).getString("move")).isEqualTo("e4")
        assertThat(kept.getString("summary")).isEqualTo("1. e4")
        assertThat(kept.has("other")).isFalse()

        val moves = LocalMoves()
        moves.send(kept, "").await()
        moves.send(keepMove(JSONObject().put("payload", 2))!!, "").await()
        val received = mutableListOf<JSONArray>()
        moves.listen(serial = 1) { received += it }
        val second = received.single().getJSONObject(0)
        assertThat(second.getInt("payload")).isEqualTo(2)
        assertThat(second.getInt("serial")).isEqualTo(2)
        assertThat(second.getInt("max_serial")).isEqualTo(2)
        assertThat(moves.kept).hasSize(2)
    }

    @Test
    fun `a move too large for an event isn't kept`() = runTest {
        val big = keepMove(JSONObject().put("payload", "x".repeat(WEBXDC_MAX_UPDATE_SIZE)))!!
        val sent = LocalMoves().send(big, "")
        assertThat(runCatching { sent.await() }.exceptionOrNull()).isInstanceOf(WebxdcMoveTooLargeException::class.java)
    }

    @Test
    fun `a save holds only what localStorage can`() {
        val save = cleanWebxdcSave(JSONObject().put("level", "3").put("number", 3).put("object", JSONObject()))!!
        assertThat(save.toString()).isEqualTo(JSONObject().put("level", "3").toString())
        assertThat(cleanWebxdcSave(null)).isNull()
        assertThat(cleanWebxdcSave(JSONObject().put("huge", "x".repeat(6 * 1024 * 1024)))).isNull()
    }
}
