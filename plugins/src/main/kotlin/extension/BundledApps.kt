/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package extension

import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputDirectory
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

    @TaskAction
    fun bundle() {
        val from = folder.get().asFile
        check(from)
        val out = outputDirectory.get().asFile.resolve("haven_apps")
        out.deleteRecursively()
        from.copyRecursively(out)
    }

    /** A mistake here would only show as an app missing from the list. */
    private fun check(from: File) {
        val list = from.resolve("bundled.json")
        if (!list.isFile) fail("there's no bundled.json in $from")
        val json = try {
            JsonSlurper().parse(list)
        } catch (e: RuntimeException) {
            fail("$list isn't JSON: ${e.message}")
        }
        val apps = (json as? Map<*, *>)?.get("bundled") as? List<*> ?: fail("$list has no \"bundled\" list")
        val ids = HashSet<String>()
        for (app in apps) {
            fun text(key: String) = ((app as? Map<*, *>)?.get(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
            val id = text("id") ?: fail("an app in $list has no id")
            if (!ids.add(id)) fail("two apps in $list have the id \"$id\"")
            val type = text("type")
            if (type != "game" && type != "widget") fail("\"$id\" in $list has a type other than \"game\" or \"widget\"")
            if (text("name") == null) fail("\"$id\" in $list has no name")
            val url = text("url") ?: fail("\"$id\" in $list has no url")
            if (type == "widget") {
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
    }

    private fun fail(message: String): Nothing = throw GradleException("HAVEN_BUNDLED_APPS: $message")

    private companion object {
        val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
        val WEB_URL = Regex("^https?://", RegexOption.IGNORE_CASE)
    }
}
