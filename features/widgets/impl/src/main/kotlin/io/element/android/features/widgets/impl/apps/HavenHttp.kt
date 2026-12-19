/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import android.net.Uri
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The server (or a proxy in front of it) turned a request down. */
class HavenHttpException(val status: Int, val errcode: String?, val retryAfterMs: Long?) : IOException("HTTP $status ${errcode.orEmpty()}") {
    val isTooLarge get() = errcode == "M_TOO_LARGE" || status == 413
    val isRateLimit get() = errcode == "M_LIMIT_EXCEEDED" || status == 429
}

/**
 * Haven: the Client-Server API calls the apps need that the SDK doesn't wrap, or whose errors it doesn't tell apart. Uses
 * its own OkHttp client without the app's logging interceptor, so the access token can't end up in logs.
 */
@SingleIn(SessionScope::class)
@Inject
class HavenHttp(
    private val matrixClient: MatrixClient,
    okHttpClient: OkHttpClient,
) {
    private val http = okHttpClient.newBuilder()
        .apply { interceptors().clear() }
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val user get() = Uri.encode(matrixClient.sessionId.value)

    private fun accountDataPath(type: String, roomId: String?): String =
        "/_matrix/client/v3/user/$user" + (roomId?.let { "/rooms/${Uri.encode(it)}" } ?: "") + "/account_data/${Uri.encode(type)}"

    /** The user's account data of [type] (for a room, when given), or null when it has never been set. */
    suspend fun getAccountData(type: String, roomId: String? = null): JSONObject? = try {
        call("GET", accountDataPath(type, roomId))
    } catch (e: HavenHttpException) {
        if (e.status == 404) null else throw e
    }

    suspend fun putAccountData(type: String, content: JSONObject, roomId: String? = null) {
        call("PUT", accountDataPath(type, roomId), content)
    }

    suspend fun call(method: String, path: String, body: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
        send(method, path, body?.toString()?.toRequestBody(JSON))
    }

    /** Uploads a file to the user's homeserver. Its mxc:// URI. */
    suspend fun upload(file: File, name: String?, mimeType: String?): String = withContext(Dispatchers.IO) {
        val path = "/_matrix/media/v3/upload" + (name?.let { "?filename=" + Uri.encode(it) } ?: "")
        val type = mimeType?.toMediaTypeOrNull() ?: "application/octet-stream".toMediaType()
        send("POST", path, file.asRequestBody(type)).optString("content_uri").ifEmpty { throw IOException("The server gave no address for the file") }
    }

    private suspend fun send(method: String, path: String, body: RequestBody?): JSONObject {
        val credentials = matrixClient.havenRawCredentials().getOrThrow()
        val request = Request.Builder()
            .url(credentials.homeserverUrl.trimEnd('/') + path)
            .header("Authorization", "Bearer ${credentials.accessToken}")
            .method(method, body)
            .build()
        return http.newCall(request).execute().use { response ->
            val json = runCatching { JSONObject(response.body.string()) }.getOrDefault(JSONObject())
            if (!response.isSuccessful) {
                throw HavenHttpException(
                    status = response.code,
                    errcode = json.optString("errcode").takeIf { it.isNotEmpty() },
                    retryAfterMs = response.header("Retry-After")?.toLongOrNull()?.times(1000)
                        ?: json.optLong("retry_after_ms").takeIf { it > 0 },
                )
            }
            json
        }
    }

    /** Downloads a file from the web (not the homeserver: it's sent nothing about the user). */
    suspend fun download(url: String, to: File, maxSize: Long) = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw HavenHttpException(response.code, null, null)
            to.outputStream().use { out ->
                val source = response.body.byteStream()
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxSize) throw IOException("The file is too big")
                    out.write(buffer, 0, read)
                }
            }
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}
