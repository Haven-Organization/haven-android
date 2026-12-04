/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package extension

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

/*
 * Haven: widgets and games built into the app, which everyone gets with it. Opt-in, with HAVEN_BUNDLED_APPS set in the
 * environment, or haven.bundledApps in local.properties, to a folder with a bundled.json and the files it names (a path
 * from the project's folder, or an absolute one). See docs/haven-bundled-apps.md.
 *
 * Unset, the app has none. Releases have those in bundled-apps/.
 *
 * A widget whose site is in the app can be made by the build from its project's repository, with an "export" in its
 * entry: see docs/haven-bundled-apps.md.
 */

/** The folder HAVEN_BUNDLED_APPS is set to, or null for a build without bundled apps. */
fun Project.havenBundledApps(): File? =
    (System.getenv("HAVEN_BUNDLED_APPS") ?: readLocalProperty("haven.bundledApps")).orEmpty().trim()
        .takeIf { it.isNotEmpty() }
        ?.let { rootProject.file(it) }

/** Puts the bundled apps in `haven_apps/` of [outputDirectory], an assets folder. */
abstract class BundleAppsTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val folder: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    /** Where the repositories of exported widgets are kept between builds, each with its Python environment. */
    @get:Internal
    abstract val cacheDirectory: DirectoryProperty

    /** The Python that sets up their environments (HAVEN_PYTHON, else python3). */
    @get:Input
    abstract val python: Property<String>

    @TaskAction
    fun bundle() {
        val from = folder.get().asFile
        val exports = check(from)
        val out = outputDirectory.get().asFile.resolve("haven_apps")
        out.deleteRecursively()
        from.copyRecursively(out)
        for ((folder, export) in exports) export(export, out.resolve(folder))
    }

    /** A site exported from its repository at a commit (an entry's "export"). */
    private class Export(val id: String, val repo: String, val commit: String, val args: List<String>, val config: Map<*, *>?, val page: String)

    private fun export(export: Export, to: File) {
        val checkout = cacheDirectory.get().asFile.resolve("${export.id}-${export.commit}")
        val python = checkout.resolve(".haven-venv/bin/python")
        if (!checkout.resolve(".haven-ready").isFile) {
            logger.lifecycle("Fetching ${export.id}'s widget from ${export.repo} at ${export.commit}")
            checkout.deleteRecursively()
            checkout.mkdirs()
            run(checkout, "git", "init", "-q")
            run(checkout, "git", "fetch", "-q", "--depth", "1", export.repo, export.commit)
            run(checkout, "git", "-c", "advice.detachedHead=false", "checkout", "-q", "FETCH_HEAD")
            run(checkout, this.python.get(), "-m", "venv", ".haven-venv")
            if (checkout.resolve("requirements.txt").isFile) {
                run(checkout, python.path, "-m", "pip", "install", "-q", "--disable-pip-version-check", "-r", "requirements.txt")
            }
            checkout.resolve(".haven-ready").writeText(export.commit)
        }
        to.deleteRecursively()
        to.parentFile.mkdirs()
        run(checkout, python.path, *export.args.toTypedArray(), to.path, env = mapOf("PYTHONPATH" to checkout.path))
        export.config?.let { to.resolve("config.json").writeText(JsonOutput.prettyPrint(JsonOutput.toJson(it)) + "\n") }
        if (!to.resolve(export.page).isFile) fail("exporting \"${export.id}\" made no ${export.page}")
    }

    private fun run(dir: File, vararg command: String, env: Map<String, String> = emptyMap()) {
        val process = ProcessBuilder(*command).directory(dir).redirectErrorStream(true).apply { environment().putAll(env) }.start()
        val output = process.inputStream.bufferedReader().readText()
        if (process.waitFor() != 0) fail("${command.joinToString(" ")} failed in $dir:\n$output")
    }

    /** A mistake here would only show as an app missing from the list. Returns the sites to export, by folder. */
    private fun check(from: File): Map<String, Export> {
        val list = from.resolve("bundled.json")
        if (!list.isFile) fail("there's no bundled.json in $from")
        val json = try {
            JsonSlurper().parse(list)
        } catch (e: RuntimeException) {
            fail("$list isn't JSON: ${e.message}")
        }
        val apps = (json as? Map<*, *>)?.get("bundled") as? List<*> ?: fail("$list has no \"bundled\" list")
        val ids = HashSet<String>()
        val exports = LinkedHashMap<String, Export>()
        for (app in apps) {
            fun text(key: String) = ((app as? Map<*, *>)?.get(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
            val id = text("id") ?: fail("an app in $list has no id")
            if (!ids.add(id)) fail("two apps in $list have the id \"$id\"")
            val type = text("type")
            if (type != "game" && type != "widget") fail("\"$id\" in $list has a type other than \"game\" or \"widget\"")
            if (text("name") == null) fail("\"$id\" in $list has no name")
            val url = text("url") ?: fail("\"$id\" in $list has no url")
            if (type == "widget") {
                val exportEntry = (app as? Map<*, *>)?.get("export")
                if (exportEntry != null) {
                    // A site in the app, made from its repository: served on a host named after the id
                    if (!HOST_LABEL.matches(id)) fail("\"$id\" in $list has its site in the app, so its id can only have a-z, 0-9 and -")
                    val path = url.substringBefore('?').substringBefore('#')
                    if (SCHEME.containsMatchIn(path) || path.startsWith("/") || ".." in path.split('/') || '/' !in path) {
                        fail("\"$id\" in $list has an export, so its url has to be the path of its page in a folder, such as sites/$id/index.html")
                    }
                    val e = exportEntry as? Map<*, *> ?: fail("\"$id\" in $list has an export that isn't an object")
                    val site = path.substringBeforeLast('/')
                    if (exports.put(site, export(id, e, list, page = path.substringAfterLast('/'))) != null) fail("two exported sites in $list are in $site")
                    continue
                }
                if (!WEB_URL.containsMatchIn(url)) fail("\"$id\" in $list is a widget, so its url has to be an http(s) one")
                for (key in listOf("shared_memory", "microphone", "world_relay")) {
                    val value = (app as? Map<*, *>)?.get(key) ?: continue
                    if (value !is Boolean) fail("\"$id\" in $list has a $key other than true or false")
                    if (value && !url.startsWith("https://", ignoreCase = true)) fail("\"$id\" in $list has $key, so its url has to be an https one")
                }
                continue
            }
            for (file in listOfNotNull(url, text("icon"))) {
                if (SCHEME.containsMatchIn(file)) continue
                if (file.startsWith("/") || ".." in file.split('/') || !from.resolve(file).isFile) fail("\"$id\" in $list names $file, which isn't in $from")
            }
        }
        if (exports.keys.any { a -> exports.keys.any { b -> a != b && b.startsWith("$a/") } }) fail("one exported site in $list is in another's folder")
        return exports
    }

    private fun export(id: String, e: Map<*, *>, list: File, page: String): Export {
        val repo = (e["repo"] as? String)?.takeIf { it.startsWith("https://") } ?: fail("\"$id\"'s export in $list needs an https repo")
        val commit = (e["commit"] as? String)?.takeIf { COMMIT.matches(it) } ?: fail("\"$id\"'s export in $list needs a commit, as a full hash")
        val args = (e["command"] as? List<*>)?.map { it as? String ?: fail("\"$id\"'s export command in $list has something other than text") }
            ?.takeIf { it.isNotEmpty() } ?: fail("\"$id\"'s export in $list needs a command")
        val config = e["config"]?.let { it as? Map<*, *> ?: fail("\"$id\"'s export config in $list isn't an object") }
        return Export(id, repo, commit, args, config, page)
    }

    private fun fail(message: String): Nothing = throw GradleException("HAVEN_BUNDLED_APPS: $message")

    private companion object {
        val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
        val WEB_URL = Regex("^https?://", RegexOption.IGNORE_CASE)
        val HOST_LABEL = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
        val COMMIT = Regex("^[0-9a-f]{40}$")
    }
}
