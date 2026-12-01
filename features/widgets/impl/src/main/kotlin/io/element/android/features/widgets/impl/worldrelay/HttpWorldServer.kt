/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.worldrelay

import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.widgets.impl.apps.HavenHttp
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.UserId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import java.io.File
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val REQUESTS_AT_ONCE = 16
private const val JSON_MAX = 16L * 1024 * 1024
private const val MEDIA_TIMEOUT_MS = 10 * 60_000L
private const val CALL_TIMEOUT_MS = 60_000L
private const val LIVEKIT_TIMEOUT_MS = 15_000L
private const val LIVEKIT_REPLY_MAX = 64L * 1024
private const val WELL_KNOWN_MS = 10 * 60_000L

private val LOCAL_NAT64 = listOf(0, 0x64, 0xff, 0x9b, 0, 1)
private val NAT64 = listOf(0, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0)

/** Addresses on the device, its network or a carrier's, rather than on the internet. */
internal fun isPrivateAddress(address: InetAddress): Boolean {
    val bytes = address.address.map { it.toInt() and 0xff }
    if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) {
        return true
    }
    return if (address is Inet6Address) {
        // NAT64, which mobile networks put IPv4 in
        if (bytes.take(12) == NAT64) return isPrivateAddress(InetAddress.getByAddress(address.address.copyOfRange(12, 16)))
        // Unique local, and other IPv4 in IPv6 (mapped, 6to4, Teredo), which has private ones too
        bytes[0] and 0xfe == 0xfc || bytes.take(6) == LOCAL_NAT64 || bytes.take(10).all { it == 0 } || bytes[0] == 0x20 && bytes[1] == 0x02 ||
            bytes[0] == 0x20 && bytes[1] == 0x01 && bytes[2] == 0 && bytes[3] == 0
    } else {
        // This network, carriers', benchmarks' and reserved ones
        bytes[0] == 0 || bytes[0] >= 240 || (bytes[0] == 100 && bytes[1] in 64..127) || (bytes[0] == 198 && bytes[1] in 18..19) ||
            (bytes[0] == 192 && bytes[1] == 0 && bytes[2] == 0)
    }
}

/**
 * Haven: the world relay's calls, with clients of its own without the app's logging interceptors, so that neither the access
 * token nor what's sent can end up in logs. See [HavenHttp].
 */
@SingleIn(SessionScope::class)
@Inject
class HttpWorldServer(
    private val matrixClient: MatrixClient,
    okHttpClient: OkHttpClient,
) : WorldServer {
    private val http = okHttpClient.newBuilder()
        .apply { interceptors().clear() }
        // Its own, so that a sync that waits and many downloads don't hold up the rest of the app
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = REQUESTS_AT_ONCE })
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    /** Takes what it's sent to one address: it goes to no other, and not onto the user's own network. */
    private val outside = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .callTimeout(LIVEKIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()
    private val publicOnly = outside.newBuilder().dns(PublicDns(outside.dns)).build()

    private val mediaCache = WorldMediaCache(File(matrixClient.sessionPaths.cacheDirectory, "haven_world_media"))
    private var wellKnown: JsonObject? = null
    private var wellKnownAt = 0L

    override val userId get() = matrixClient.sessionId.value
    override val deviceId get() = matrixClient.deviceId.value
    override val domain get() = matrixClient.userIdServerName()
    override val displayName get() = matrixClient.userProfile.value.displayName
    override val avatarUrl get() = matrixClient.userProfile.value.avatarUrl

    override suspend fun call(method: String, path: List<String>, query: List<Pair<String, String>>, body: JsonElement?, timeoutMs: Long?): JsonObject {
        val client = timeoutMs?.let { http.newBuilder().callTimeout(it, TimeUnit.MILLISECONDS).build() } ?: http
        val request = request(method, path, query, body?.toString()?.toRequestBody(JSON) ?: if (method == "GET" || method == "DELETE") null else EMPTY)
        return client.newCall(request).await { response -> parse(response, text(response, JSON_MAX)) }
    }

    override suspend fun download(path: List<String>, query: List<Pair<String, String>>, maxBytes: Long): Media? {
        val key = pathOf(path) + "?" + searchOf(query)
        withContext(Dispatchers.IO) { mediaCache.get(key) }?.let { return it }
        val client = http.newBuilder().callTimeout(MEDIA_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
        return client.newCall(request("GET", path, query, null)).await { response ->
            if (!response.isSuccessful) parse(response, text(response, LIVEKIT_REPLY_MAX))
            mediaCache.put(key, response.header("Content-Type") ?: "application/octet-stream", response.body.byteStream(), maxBytes)
        }
    }

    override suspend fun upload(data: RelayData, name: String?, type: String): String {
        val client = http.newBuilder().callTimeout(MEDIA_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
        val body = data.bytes.toRequestBody(type.toMediaTypeOrNull() ?: "application/octet-stream".toMediaType(), data.offset, data.size)
        val request = request("POST", listOf("_matrix", "media", "v3", "upload"), listOfNotNull(name?.let { "filename" to it }), body)
        val json = client.newCall(request).await { response -> parse(response, text(response, JSON_MAX)) }
        return json["content_uri"].textOrNull() ?: throw IOException("No content URI")
    }

    override suspend fun wellKnown(): JsonObject? {
        wellKnown?.takeIf { System.currentTimeMillis() - wellKnownAt < WELL_KNOWN_MS }?.let { return it }
        val request = Request.Builder().url("https://$domain/.well-known/matrix/client").build()
        val json = http.newCall(request).await { response ->
            if (response.isSuccessful) runCatching { Json.parseToJsonElement(text(response, JSON_MAX)) as? JsonObject }.getOrNull() else null
        }
        wellKnown = json
        wellKnownAt = System.currentTimeMillis()
        return json
    }

    override suspend fun liveKitPass(address: String, body: JsonObject, trusted: Boolean): LiveKitReply? {
        val request = Request.Builder().url("$address/sfu/get").post(body.toString().toRequestBody(JSON)).build()
        // Through a proxy, where the name leads can't be known
        if (!trusted && hasProxy(address)) return null
        return try {
            (if (trusted) outside else publicOnly).newCall(request).await { response -> LiveKitReply(response.code, text(response, LIVEKIT_REPLY_MAX)) }
        } catch (_: IOException) {
            null
        }
    }

    override suspend fun setBlocked(userId: String, blocked: Boolean) {
        val user = UserId(userId)
        (if (blocked) matrixClient.ignoreUser(user) else matrixClient.unignoreUser(user)).getOrThrow()
    }

    private fun hasProxy(address: String): Boolean =
        publicOnly.proxy != null || runCatching { publicOnly.proxySelector.select(URI(address)) }.getOrNull().orEmpty().any { it != Proxy.NO_PROXY }

    private suspend fun request(method: String, path: List<String>, query: List<Pair<String, String>>, body: RequestBody?): Request {
        val credentials = matrixClient.havenRawCredentials().getOrThrow()
        val search = searchOf(query)
        return Request.Builder()
            .url(credentials.homeserverUrl.trimEnd('/') + pathOf(path) + if (search.isEmpty()) "" else "?$search")
            .header("Authorization", "Bearer ${credentials.accessToken}")
            .method(method, body)
            .build()
    }

    private fun searchOf(query: List<Pair<String, String>>) = query.joinToString("&") { (key, value) -> "${percentEncoded(key)}=${percentEncoded(value)}" }

    private fun parse(response: Response, text: String): JsonObject {
        val json = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        if (!response.isSuccessful) throw ServerException(response.code, json?.get("errcode").textOrNull(), json?.get("error").textOrNull())
        return json ?: throw IOException("Not a JSON object")
    }

    private fun text(response: Response, max: Long): String = bytes(response, max)?.decodeToString() ?: throw IOException("The answer is too big")

    /** Null when there's more than [max]. */
    private fun bytes(response: Response, max: Long): ByteArray? {
        val source = response.body.source()
        val buffer = Buffer()
        while (buffer.size <= max) {
            if (source.read(buffer, 64 * 1024) < 0) return buffer.readByteArray()
        }
        return null
    }

    /** Runs the call, ending it when nobody waits for it any more. */
    private suspend fun <T> Call.await(read: (Response) -> T): T = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel() }
            enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

                    override fun onResponse(call: Call, response: Response) {
                        val result = runCatching { response.use(read) }
                        result.fold(continuation::resume, continuation::resumeWithException)
                    }
                }
            )
        }
    }

    /** Names that lead only to the internet: one that's public can still have an address on the user's network. */
    private class PublicDns(private val dns: Dns) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addresses = dns.lookup(hostname)
            if (addresses.any(::isPrivateAddress)) throw UnknownHostException("Not a public address")
            return addresses
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()
        val EMPTY = "{}".toRequestBody(JSON)
    }
}
