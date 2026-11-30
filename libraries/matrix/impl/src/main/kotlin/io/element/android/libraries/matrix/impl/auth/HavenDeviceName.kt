/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.impl.auth

import android.net.Uri
import dev.zacsweers.metro.Inject
import io.element.android.libraries.sessionstorage.api.SessionData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import timber.log.Timber
import java.util.concurrent.TimeUnit

/**
 * Haven: clears a device's name. Logging in with OAuth (with a QR code too), it's the server that names the device, after
 * the app and what it can tell of the device.
 */
@Inject
class HavenDeviceName(
    private val okHttpClient: () -> OkHttpClient,
) {
    /** Whether it was cleared. */
    suspend fun clear(sessionData: SessionData): Boolean = withContext(Dispatchers.IO) {
        try {
            // Without the app's logging interceptor, so the access token can't end up in logs
            val http = okHttpClient().newBuilder().apply { interceptors().clear() }.callTimeout(10, TimeUnit.SECONDS).build()
            val request = Request.Builder()
                .url(sessionData.homeserverUrl.trimEnd('/') + "/_matrix/client/v3/devices/" + Uri.encode(sessionData.deviceId))
                .header("Authorization", "Bearer ${sessionData.accessToken}")
                .put("""{"display_name":""}""".toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) Timber.w("Couldn't clear the device's name: HTTP %d", response.code)
                response.isSuccessful
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Couldn't clear the device's name")
            false
        }
    }
}
