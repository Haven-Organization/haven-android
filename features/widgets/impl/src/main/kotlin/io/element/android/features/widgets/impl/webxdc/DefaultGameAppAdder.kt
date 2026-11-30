/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import android.content.Context
import dev.zacsweers.metro.ContributesBinding
import io.element.android.features.social.api.AppChoice
import io.element.android.features.social.api.GameApp
import io.element.android.features.social.api.GameSource
import io.element.android.features.social.api.HavenAppPrompts
import io.element.android.features.social.api.HavenAppsService
import io.element.android.features.social.api.newGameAppId
import io.element.android.features.widgets.api.GameAppAdder
import io.element.android.features.widgets.api.GameInMessage
import io.element.android.features.widgets.api.isWebxdcFile
import io.element.android.features.widgets.api.webxdcFallbackName
import io.element.android.features.widgets.api.webxdcIconDataUrl
import io.element.android.features.widgets.impl.R
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber
import java.io.File

@ContributesBinding(SessionScope::class)
class DefaultGameAppAdder(
    @ApplicationContext private val context: Context,
    private val matrixClient: MatrixClient,
    private val appsService: HavenAppsService,
    private val files: GameFiles,
) : GameAppAdder {
    override suspend fun add(game: GameInMessage, prompts: HavenAppPrompts) {
        try {
            withContext(Dispatchers.IO) { addGame(game, prompts) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "webxdc: couldn't add a game to Apps")
            val reason = if (e is WebxdcArchiveException) R.string.webxdc_not_a_game else R.string.games_check_connection
            prompts.error(context.getString(R.string.games_add_failed_title), context.getString(reason))
        }
    }

    private suspend fun addGame(game: GameInMessage, prompts: HavenAppPrompts) {
        val file = File.createTempFile("game", null, context.cacheDir)
        try {
            files.download(game.source, game.mimeType, game.fileName, file)
            val flash = !isWebxdcFile(game.fileName, game.mimeType)
            val archive = if (flash) null else WebxdcArchive.read(file)
            val name = archive?.name ?: webxdcFallbackName(game.fileName) ?: game.fileName
            val source = sourceOf(game, name, file, prompts) ?: return
            val saveKey = archive?.saveKey ?: webxdcSaveKey(file)
            val app = GameApp(
                id = newGameAppId(saveKey),
                name = name,
                source = source,
                saveKey = saveKey,
                icon = archive?.icon?.let(::webxdcIconDataUrl),
                flash = flash,
                fileName = game.fileName,
                mimeType = game.mimeType,
                size = game.size,
                origin = GameApp.Origin(game.roomId, game.eventId, game.roomName),
                usesMoves = archive?.usesMoves ?: false,
            )
            appsService.addGameApp(app).getOrThrow()
            // Into the device cache now, while the file can be had
            if (source is GameSource.Event) runCatching { files.withFile(app) {} }.onFailure { Timber.w(it, "Couldn't cache a game") }
        } finally {
            file.delete()
        }
    }

    /** Where the game's file is fetched from, asking for one that's encrypted. Null when the user canceled. */
    private suspend fun sourceOf(game: GameInMessage, name: String, file: File, prompts: HavenAppPrompts): GameSource? {
        val encrypted = game.source.json?.let { runCatching { JSONObject(it).has("file") }.getOrNull() } ?: false
        if (!encrypted) return GameSource.Mxc(game.source.safeUrl)
        val upload = prompts.choose(
            context.getString(R.string.games_encrypted_title),
            context.getString(R.string.games_encrypted_text, name),
            listOf(
                AppChoice(
                    value = false,
                    label = context.getString(R.string.games_encrypted_message),
                    caption = context.getString(R.string.games_encrypted_message_caption),
                    primary = true,
                ),
                AppChoice(
                    value = true,
                    label = context.getString(R.string.games_encrypted_upload),
                    caption = context.getString(R.string.games_encrypted_upload_caption),
                ),
            ),
        ) ?: return null
        if (!upload) return GameSource.Event(game.roomId, game.eventId)
        return GameSource.Mxc(matrixClient.uploadMedia(game.mimeType ?: "application/octet-stream", file.readBytes()).getOrThrow())
    }
}
