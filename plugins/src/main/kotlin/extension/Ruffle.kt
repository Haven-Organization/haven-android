/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package extension

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/*
 * Haven: Ruffle (https://ruffle.rs), the Flash player, packaged into the app so Flash games (.swf files) posted in
 * rooms play like webxdc games, as Haven Desktop does (its scripts/fetch-ruffle.mjs). Opt-in, with HAVEN_RUFFLE set in
 * the environment, or haven.ruffle in local.properties:
 *
 *   HAVEN_RUFFLE=latest         the latest stable release, from npm (@ruffle-rs/ruffle)
 *   HAVEN_RUFFLE=0.7.1          that release (any version or dist-tag npm has, such as "nightly")
 *   HAVEN_RUFFLE=/path/to/copy  your own copy: a folder with ruffle.js in it, Ruffle's "web-selfhosted" .zip, or an
 *                               npm package .tgz
 *
 * Unset, the app has no Flash support, and shows .swf files as plain files.
 */

/** What HAVEN_RUFFLE is set to, or "" for a build without Ruffle. */
fun Project.havenRuffle(): String = (System.getenv("HAVEN_RUFFLE") ?: readLocalProperty("haven.ruffle")).orEmpty().trim()

/**
 * Puts Ruffle's files in `ruffle/` of [outputDirectory], an assets folder, with ruffle.json listing its version and
 * files (Desktop's res/ruffle/).
 */
abstract class FetchRuffleTask : DefaultTask() {
    /** What HAVEN_RUFFLE is set to. */
    @get:Input
    abstract val ruffle: Property<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    init {
        // An exact release from npm is the same every time; "latest", a dist-tag or a copy of one's own may not be.
        outputs.upToDateWhen { EXACT_VERSION.matches(ruffle.get()) }
    }

    @TaskAction
    fun fetch() {
        val wanted = ruffle.get().trim()
        val copy = File(wanted)
        val picked = when {
            copy.exists() -> fromCopy(copy)
            wanted == "stable" -> fromNpm("latest")
            NPM_SPEC.matches(wanted) -> fromNpm(wanted)
            else -> fail("\"$wanted\" isn't \"latest\", a Ruffle version, or a file or folder that exists")
        }
        val out = outputDirectory.get().asFile.resolve("ruffle")
        out.deleteRecursively()
        out.mkdirs()
        for ((name, bytes) in picked.files) out.resolve(name).writeBytes(bytes)
        val files = picked.files.keys.filter { !it.startsWith("LICENSE") }.sorted()
        val json = buildString {
            append("{\n    \"version\": \"").append(picked.version.jsonEscaped()).append("\",\n    \"files\": [\n")
            append(files.joinToString(",\n") { "        \"${it.jsonEscaped()}\"" })
            append("\n    ]\n}\n")
        }
        out.resolve("ruffle.json").writeText(json)
        logger.lifecycle("HAVEN_RUFFLE: Ruffle ${picked.version} packaged for Flash games (${files.size} files)")
    }

    private class Picked(val files: Map<String, ByteArray>, val version: String)

    private fun fail(message: String): Nothing = throw GradleException("HAVEN_RUFFLE: $message")

    private fun fromNpm(spec: String): Picked {
        val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()
        fun get(url: String): HttpResponse<ByteArray> =
            http.send(HttpRequest.newBuilder(URI(url)).GET().build(), HttpResponse.BodyHandlers.ofByteArray())

        val infoUrl = "$REGISTRY/${URLEncoder.encode(spec, Charsets.UTF_8)}"
        val info = get(infoUrl)
        if (info.statusCode() != 200) fail("npm has no Ruffle \"$spec\" (${info.statusCode()} from $REGISTRY)")
        val text = info.body().decodeToString()
        fun field(name: String) = Regex("\"$name\"\\s*:\\s*\"([^\"]+)\"").find(text)?.groupValues?.get(1)
        val tarball = field("tarball")
        val integrity = field("integrity")
        if (tarball == null || integrity == null) fail("npm's details for Ruffle \"$spec\" have no tarball or integrity hash")
        logger.lifecycle("HAVEN_RUFFLE: downloading $tarball")
        val download = get(tarball)
        if (download.statusCode() != 200) fail("couldn't download $tarball (${download.statusCode()})")
        val bytes = download.body()
        // The registry's own hash of the package: what was downloaded is what was published.
        val algorithm = integrity.substringBefore('-')
        val expected = integrity.substringAfter('-')
        val digest = when (algorithm) {
            "sha512" -> "SHA-512"
            "sha384" -> "SHA-384"
            "sha256" -> "SHA-256"
            else -> fail("npm gave an integrity hash of a kind this doesn't check ($algorithm)")
        }
        if (Base64.getEncoder().encodeToString(MessageDigest.getInstance(digest).digest(bytes)) != expected) {
            fail("the download of Ruffle \"$spec\" doesn't match npm's integrity hash")
        }
        return pickRuffle(readTar(GZIPInputStream(ByteArrayInputStream(bytes)).readBytes()), "npm's Ruffle \"$spec\"")
    }

    private fun fromCopy(copy: File): Picked {
        if (copy.isDirectory) {
            val files = copy.walkTopDown().filter { it.isFile }.associate { it.relativeTo(copy).invariantSeparatorsPath to it.readBytes() }
            return pickRuffle(files, copy.path)
        }
        val bytes = copy.readBytes()
        return when {
            bytes.size > 2 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4b.toByte() -> pickRuffle(readZip(bytes), copy.path)
            bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte() ->
                pickRuffle(readTar(GZIPInputStream(ByteArrayInputStream(bytes)).readBytes()), copy.path)
            else -> fail("${copy.path} isn't a folder, a .zip or a .tgz")
        }
    }

    /** Ruffle's own files, from wherever ruffle.js is in a copy, with the version it says it is. */
    private fun pickRuffle(files: Map<String, ByteArray>, source: String): Picked {
        val main = files.keys.filter { MAIN.containsMatchIn(it) }.minByOrNull { it.length }
            ?: fail("$source has no ruffle.js in it")
        val dir = main.removeSuffix("ruffle.js")
        val picked = files.filterKeys { it.startsWith(dir) && WANTED.matches(it.removePrefix(dir)) }.mapKeys { it.key.removePrefix(dir) }
        if (picked.keys.none { it.endsWith(".wasm") }) fail("$source has no Ruffle .wasm files next to ruffle.js")
        val version = files["${dir}package.json"]?.decodeToString()
            ?.let { Regex("\"version\"\\s*:\\s*\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
            ?: "custom"
        return Picked(picked, version)
    }

    /** The files of a tar archive, by path. Enough of the format for npm's package tarballs. */
    private fun readTar(buffer: ByteArray): Map<String, ByteArray> {
        val files = LinkedHashMap<String, ByteArray>()
        var longName: String? = null
        var at = 0
        while (at + 512 <= buffer.size) {
            if ((at until at + 512).all { buffer[it] == 0.toByte() }) break
            fun field(start: Int, length: Int) = String(buffer, at + start, length, Charsets.UTF_8).substringBefore('\u0000')
            val size = field(124, 12).trim().ifEmpty { "0" }.toInt(8)
            val type = field(156, 1)
            val prefix = field(345, 155)
            val name = longName ?: if (prefix.isNotEmpty()) "$prefix/${field(0, 100)}" else field(0, 100)
            longName = null
            val body = buffer.copyOfRange(at + 512, (at + 512 + size).coerceAtMost(buffer.size))
            when (type) {
                // A pax header: the next file's own name may be in it.
                "x" -> longName = Regex("(?:^|\n)\\d+ path=([^\n]*)\n").find(body.decodeToString())?.groupValues?.get(1)
                "L" -> longName = body.decodeToString().substringBefore('\u0000')
                "0", "" -> files[name] = body
            }
            at += 512 + (size + 511) / 512 * 512
        }
        return files
    }

    private fun readZip(bytes: ByteArray): Map<String, ByteArray> {
        val files = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory) files[entry.name] = zip.readBytes()
            }
        }
        return files
    }

    private fun String.jsonEscaped() = replace("\\", "\\\\").replace("\"", "\\\"")

    private companion object {
        const val REGISTRY = "https://registry.npmjs.org/@ruffle-rs/ruffle"

        /** Files of Ruffle's that the app needs: its scripts, its wasm, and its licenses. */
        val WANTED = Regex("^(?:[^/]+\\.js|[^/]+\\.wasm|LICENSE[^/]*)$")
        val MAIN = Regex("(^|/)ruffle\\.js$")
        val NPM_SPEC = Regex("^[A-Za-z0-9][\\w.+-]*$")
        val EXACT_VERSION = Regex("^\\d+\\.\\d+\\.\\d+$")
    }
}
