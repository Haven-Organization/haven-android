/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import android.content.Context
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.social.api.GameApp
import io.element.android.features.social.api.GameSource
import io.element.android.features.widgets.api.isGameFile
import io.element.android.features.widgets.impl.apps.HavenHttp
import io.element.android.libraries.di.CacheDirectory
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.media.MediaSource
import io.element.android.libraries.matrix.api.room.CreateTimelineParams
import io.element.android.libraries.matrix.api.timeline.MatrixTimelineItem
import io.element.android.libraries.matrix.api.timeline.item.event.FileMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.MessageContent
import io.element.android.libraries.matrix.api.timeline.item.event.RedactedContent
import io.element.android.libraries.sessionstorage.api.SessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.security.MessageDigest
import kotlin.time.Duration.Companion.seconds

enum class GameProblem {
    /** Its message was deleted, or is no longer a game. */
    Deleted,

    /** The server didn't give us its message. */
    Missing,

    /** The user isn't in the room its message is in. */
    Left,

    /** It couldn't be downloaded: it may work later. */
    Download,
}

/** A game's file can't be had. */
class GameUnavailableException(val problem: GameProblem) : Exception("The game's file is unavailable: $problem")

/** The message a game was shared in. */
class GameMessage(val file: FileMessageType, val content: JSONObject?) {
    /** The file's mxc:// URI, when anyone can fetch it: null for an encrypted one. */
    val plainUrl: String? = (content?.opt("url") as? String)?.takeIf { it.startsWith("mxc://") && content.optJSONObject("file") == null }
}

/**
 * Haven: fetching the files of game apps from wherever they are, like Haven Desktop's gameSource.ts and gameFileCache.ts.
 *
 * Files are kept in a device cache, so opening a game doesn't download it again. An encrypted one is kept decrypted: the
 * key is in its message, and that way the game still plays on this device once the message is gone or the user has left
 * the room. Past [MAX_TOTAL_BYTES], the games played longest ago are dropped first; a game's file goes when the last app
 * using it is removed.
 */
@SingleIn(SessionScope::class)
@Inject
class GameFiles(
    @ApplicationContext private val context: Context,
    @CacheDirectory cacheDirectory: File,
    private val matrixClient: MatrixClient,
    private val http: HavenHttp,
    private val sessionStore: SessionStore,
) {
    private val allDir = File(cacheDirectory, "haven_games")
    private val dir = File(allDir, sha(matrixClient.sessionId.value))
    private val metaFile = File(dir, "meta.json")
    private val mutex = Mutex()
    private var tidied = false

    private class Meta(val size: Long, val lastUsed: Long, val appIds: List<String>)

    /** Runs [use] with a game app's file. Throws [GameUnavailableException] when it can't be had. */
    suspend fun <T> withFile(app: GameApp, use: (File) -> T): T = withContext(Dispatchers.IO) {
        val key = when (val source = app.source) {
            is GameSource.Mxc -> source.url
            is GameSource.Event -> "event:${source.roomId}/${source.eventId}"
            is GameSource.Web -> null
        }
        tidy()
        // Read while the cache is held, so it can't be dropped meanwhile
        if (key != null) {
            mutex.withLock {
                val file = cached(key, app.id)
                if (file != null) runCatching { return@withContext use(file) }.onFailure { Timber.w(it, "A cached game file couldn't be used") }
            }
        }
        val temp = File.createTempFile("game", null, context.cacheDir)
        try {
            try {
                fetch(app, temp)
            } catch (e: GameUnavailableException) {
                throw e
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Timber.w(e, "Couldn't download a game app's game")
                throw GameUnavailableException(GameProblem.Download)
            }
            // Only once it has opened, so a file that can't be used isn't kept
            use(temp).also { if (key != null) runCatching { keep(key, app.id, temp) }.onFailure { Timber.w(it, "Couldn't cache a game file") } }
        } finally {
            temp.delete()
        }
    }

    private suspend fun fetch(app: GameApp, to: File) {
        when (val source = app.source) {
            is GameSource.Mxc -> download(MediaSource(source.url), app.mimeType, app.fileName, to)
            is GameSource.Event -> {
                val file = message(source.roomId, source.eventId).file
                download(file.source, file.info?.mimetype, file.filename, to)
            }
            is GameSource.Web -> if (source.url.contains("://")) {
                http.download(source.url, to, WEBXDC_MAX_ARCHIVE_SIZE)
            } else {
                context.assets.open("$BUNDLED_APPS_ASSETS/${source.url}").use { input -> to.outputStream().use { input.copyTo(it) } }
            }
        }
    }

    suspend fun download(source: MediaSource, mimeType: String?, fileName: String?, to: File) = withContext(Dispatchers.IO) {
        val media = matrixClient.matrixMediaLoader.downloadMediaFile(source, mimeType, fileName).getOrThrow()
        media.use { File(it.path()).copyTo(to, overwrite = true) }
        Unit
    }

    /** The message a game's file is in. Throws [GameUnavailableException] when it can't be had. */
    suspend fun message(roomId: String, eventId: String): GameMessage {
        val room = matrixClient.getJoinedRoom(RoomId(roomId)) ?: throw GameUnavailableException(GameProblem.Left)
        try {
            val id = EventId(eventId)
            val timeline = room.createTimeline(CreateTimelineParams.HavenFocusedAll(id)).getOrElse {
                Timber.w(it, "webxdc: couldn't open the game's timeline")
                throw GameUnavailableException(GameProblem.Missing)
            }
            try {
                val event = withTimeoutOrNull(20.seconds) {
                    timeline.timelineItems.first { items -> items.any { (it as? MatrixTimelineItem.Event)?.eventId == id } }
                        .firstNotNullOf { item -> (item as? MatrixTimelineItem.Event)?.event?.takeIf { it.eventId == id } }
                } ?: throw GameUnavailableException(GameProblem.Missing)
                if (event.content is RedactedContent) throw GameUnavailableException(GameProblem.Deleted)
                val file = (event.content as? MessageContent)?.type as? FileMessageType
                if (file == null || !isGameFile(file.filename, file.info?.mimetype)) throw GameUnavailableException(GameProblem.Deleted)
                val raw = runCatching { event.timelineItemDebugInfoProvider().originalJson?.let(::JSONObject) }.getOrNull()
                return GameMessage(file, raw?.optJSONObject("content"))
            } finally {
                runCatching { timeline.close() }
            }
        } finally {
            room.destroy()
        }
    }

    // The cache. Call these with the mutex held, but for keep and the public ones.

    /** Drops what accounts no longer logged in here had, some of it decrypted. */
    private suspend fun tidy() = mutex.withLock {
        if (tidied) return@withLock
        tidied = true
        runCatching {
            val accounts = sessionStore.getAllSessions().mapTo(HashSet()) { sha(it.userId) } + dir.name
            allDir.listFiles()?.filter { it.name !in accounts }?.forEach { it.deleteRecursively() }
        }.onFailure { Timber.w(it, "Couldn't tidy the game cache") }
    }

    /** Drops files no longer used by any of the user's games, such as ones removed on another device. */
    suspend fun prune(appIds: Set<String>) = withContext(Dispatchers.IO) {
        tidy()
        val gone = mutex.withLock { readMeta().values.flatMap { it.appIds } }.toSet() - appIds
        gone.forEach { forget(it) }
    }

    private fun readMeta(): MutableMap<String, Meta> {
        val json = runCatching { JSONObject(metaFile.readText()) }.getOrNull() ?: return HashMap()
        return json.keys().asSequence().associateWithTo(HashMap()) { key ->
            val m = json.getJSONObject(key)
            val ids = m.optJSONArray("app_ids")
            Meta(m.optLong("size"), m.optLong("last_used"), (0 until (ids?.length() ?: 0)).map { ids!!.optString(it) })
        }
    }

    private fun writeMeta(meta: Map<String, Meta>) {
        val json = JSONObject()
        for ((key, m) in meta) json.put(key, JSONObject().put("size", m.size).put("last_used", m.lastUsed).put("app_ids", JSONArray(m.appIds)))
        dir.mkdirs()
        val temp = File(metaFile.path + ".tmp")
        temp.writeText(json.toString())
        temp.renameTo(metaFile)
    }

    private fun fileOf(key: String) = File(dir, sha(key))

    private fun cached(key: String, appId: String): File? {
        val meta = readMeta()
        val known = meta[key] ?: return null
        val file = fileOf(key)
        if (!file.exists() || file.length() != known.size) return null
        meta[key] = Meta(known.size, System.currentTimeMillis(), (known.appIds + appId).distinct())
        writeMeta(meta)
        return file
    }

    private suspend fun keep(key: String, appId: String, file: File) = mutex.withLock {
        val size = file.length()
        if (size > MAX_FILE_BYTES) return@withLock
        val meta = readMeta()
        var total = meta.values.sumOf { it.size }
        for ((old, m) in meta.entries.sortedBy { it.value.lastUsed }.map { it.key to it.value }) {
            if (total + size <= MAX_TOTAL_BYTES) break
            fileOf(old).delete()
            meta.remove(old)
            total -= m.size
        }
        dir.mkdirs()
        file.copyTo(fileOf(key), overwrite = true)
        meta[key] = Meta(size, System.currentTimeMillis(), ((meta[key]?.appIds ?: emptyList()) + appId).distinct())
        writeMeta(meta)
    }

    /** Drops an app from the cache, with files no other app uses. */
    suspend fun forget(appId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val meta = readMeta()
            for ((key, m) in meta.toMap()) {
                if (appId !in m.appIds) continue
                val rest = m.appIds - appId
                if (rest.isEmpty()) {
                    fileOf(key).delete()
                    meta.remove(key)
                } else {
                    meta[key] = Meta(m.size, m.lastUsed, rest)
                }
            }
            writeMeta(meta)
        }
    }

    suspend fun cachedBytes(): Long = withContext(Dispatchers.IO) { mutex.withLock { readMeta().values.sumOf { it.size } } }

    suspend fun clear() = withContext(Dispatchers.IO) {
        mutex.withLock { dir.deleteRecursively() }
        Unit
    }

    companion object {
        const val MAX_FILE_BYTES = 32L * 1024 * 1024
        const val MAX_TOTAL_BYTES = 256L * 1024 * 1024
        private const val BUNDLED_APPS_ASSETS = "haven_apps"

        private fun sha(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
    }
}
