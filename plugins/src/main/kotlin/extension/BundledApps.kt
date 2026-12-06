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
        ?.let { File(it).takeIf(File::isAbsolute) ?: isolated.rootProject.projectDirectory.file(it).asFile }

/** Puts the bundled apps in `haven_apps/` of [outputDirectory], an assets folder. */
abstract class BundleAppsTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val folder: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    /** Where the repositories of exported widgets are kept between builds, one for each commit. */
    @get:Internal
    abstract val cacheDirectory: DirectoryProperty

    /** The Python that runs their exports (HAVEN_PYTHON, else python3). */
    @get:Input
    abstract val python: Property<String>

    init {
        // An export that follows a branch is looked up on every build, so its newest commit is always taken
        outputs.upToDateWhen { false }
    }

    @TaskAction
    fun bundle() {
        val from = folder.get().asFile
        val exports = check(from)
        val out = outputDirectory.get().asFile.resolve("haven_apps")
        out.deleteRecursively()
        from.copyRecursively(out)
        for ((folder, export) in exports) export(export, out.resolve(folder))
    }

    /**
     * A site exported from its repository (an entry's "export"): at [commit] when it's pinned to one, else at the newest
     * commit of [branch], looked up on every build.
     */
    private class Export(
        val id: String,
        val repo: String,
        val commit: String?,
        val branch: String,
        val args: List<String>,
        val config: Map<*, *>?,
        val page: String,
    )

    /** The newest commit of [branch] in [repo]. */
    private fun newestCommit(repo: String, branch: String): String {
        val output = output(cacheDirectory.get().asFile.apply { mkdirs() }, "git", "ls-remote", repo, "refs/heads/$branch")
        return output.lineSequence().map { it.substringBefore('\t').trim() }.firstOrNull { COMMIT.matches(it) }
            ?: fail("$repo has no branch $branch")
    }

    private fun export(export: Export, to: File) {
        val commit = export.commit ?: newestCommit(export.repo, export.branch)
        val cache = cacheDirectory.get().asFile
        val checkout = cache.resolve("${export.id}-$commit")
        if (!checkout.resolve(".haven-ready").isFile) {
            logger.lifecycle("Fetching ${export.id}'s widget from ${export.repo} at $commit" + if (export.commit == null) " (newest on ${export.branch})" else "")
            checkout.deleteRecursively()
            checkout.mkdirs()
            run(checkout, "git", "init", "-q")
            run(checkout, "git", "fetch", "-q", "--depth", "1", export.repo, commit)
            run(checkout, "git", "-c", "advice.detachedHead=false", "checkout", "-q", "FETCH_HEAD")
            checkout.resolve(".haven-ready").writeText(commit)
        } else {
            logger.lifecycle("${export.id}'s widget: ${export.repo} at $commit")
        }
        // Older commits' checkouts of it aren't needed again
        cache.listFiles { f -> f.isDirectory && f.name.startsWith("${export.id}-") && f.name != checkout.name && COMMIT.matches(f.name.removePrefix("${export.id}-")) }
            ?.forEach { it.deleteRecursively() }
        to.deleteRecursively()
        to.parentFile.mkdirs()
        // The export needs only Python's standard library
        run(checkout, python.get(), *export.args.toTypedArray(), to.path, env = mapOf("PYTHONPATH" to checkout.path))
        export.config?.let { to.resolve("config.json").writeText(JsonOutput.prettyPrint(JsonOutput.toJson(it)) + "\n") }
        if (!to.resolve(export.page).isFile) fail("exporting \"${export.id}\" made no ${export.page}")
    }

    private fun run(dir: File, vararg command: String, env: Map<String, String> = emptyMap()) {
        output(dir, *command, env = env)
    }

    private fun output(dir: File, vararg command: String, env: Map<String, String> = emptyMap()): String {
        val process = ProcessBuilder(*command).directory(dir).redirectErrorStream(true).apply { environment().putAll(env) }.start()
        val output = process.inputStream.bufferedReader().readText()
        if (process.waitFor() != 0) fail("${command.joinToString(" ")} failed in $dir:\n$output")
        return output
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
        // A pinned commit, as a full hash; else the newest on the branch (main by default)
        val commit = e["commit"]?.let { c -> (c as? String)?.takeIf { COMMIT.matches(it) } ?: fail("\"$id\"'s export commit in $list isn't a full hash") }
        val branch = e["branch"]?.let { b -> (b as? String)?.takeIf { BRANCH.matches(it) } ?: fail("\"$id\"'s export branch in $list isn't a branch name") }
        if (commit != null && branch != null) fail("\"$id\"'s export in $list has both a commit and a branch: give one")
        val args = (e["command"] as? List<*>)?.map { it as? String ?: fail("\"$id\"'s export command in $list has something other than text") }
            ?.takeIf { it.isNotEmpty() } ?: fail("\"$id\"'s export in $list needs a command")
        val config = e["config"]?.let { it as? Map<*, *> ?: fail("\"$id\"'s export config in $list isn't an object") }
        return Export(id, repo, commit, branch ?: "main", args, config, page)
    }

    private fun fail(message: String): Nothing = throw GradleException("HAVEN_BUNDLED_APPS: $message")

    private companion object {
        val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
        val WEB_URL = Regex("^https?://", RegexOption.IGNORE_CASE)
        val HOST_LABEL = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
        val COMMIT = Regex("^[0-9a-f]{40}$")
        val BRANCH = Regex("^[A-Za-z0-9][A-Za-z0-9._/-]*$")
    }
}
