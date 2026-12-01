/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import android.content.Context
import android.net.Uri
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import io.element.android.features.widgets.impl.R
import org.json.JSONObject
import timber.log.Timber
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.SecureRandom

/*
 * Where a game runs, like Haven Desktop's webxdc:// sandbox. The WebView loads a small host page, which holds the
 * game in a frame on an origin of the game's own (https://<game id>.haven-xdc.invalid/) and relays the game's
 * `xdc.*` messages to Haven. Every request the WebView makes is answered here: the game gets its own files and
 * nothing else (no network, as the webxdc spec requires), each with a Content-Security-Policy that also closes
 * WebSockets, and each page starts with Desktop's guard script, which takes away WebRTC (the one way out a CSP can't
 * close) and keeps the game's localStorage as the player's save.
 */

internal const val HOST_ORIGIN = "https://host.haven-xdc.invalid"
private const val GAME_DOMAIN = "haven-xdc.invalid"

internal fun gameOrigin(gameId: String) = "https://$gameId.$GAME_DOMAIN"

/** Desktop's sandbox CSP (its sw.js). */
private val CSP = listOf(
    "default-src 'self' data: blob:",
    "script-src 'self' 'unsafe-inline' 'unsafe-eval' 'wasm-unsafe-eval' data: blob:",
    "style-src 'self' 'unsafe-inline' data: blob:",
    "connect-src 'self' data: blob:",
    "form-action 'none'",
    "base-uri 'self'",
).joinToString("; ")

/** A fresh token for one run of a game: the game's messages carry it. */
internal fun newWebxdcToken(): String = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

/** What a game's pages are told about this run. */
internal class WebxdcDetails(
    val token: String,
    val selfAddr: String,
    val selfName: String,
)

internal class WebxdcSandboxClient(
    context: Context,
    private val gameId: String,
    private val archive: WebxdcArchive,
    private val details: WebxdcDetails,
    private val session: WebxdcSession,
    /** What the page keeps its copy of the save under: one for each place a save can be (gameSaveSlot). */
    private val saveSlot: String,
) : WebViewClient() {
    private val origin = gameOrigin(gameId)
    private val pageGuardSource = context.resources.openRawResource(R.raw.webxdc_page_guard).use { it.readBytes().decodeToString() }
    private val shimSource = context.resources.openRawResource(R.raw.webxdc_shim).use { it.readBytes().decodeToString() }

    /** The page the WebView loads. */
    val hostUrl = "$HOST_ORIGIN/"

    /** The app would stop along with what draws its web pages, which a widget can bring down, too. */
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        Timber.w("A game's web view stopped (crashed: ${detail.didCrash()})")
        return true
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        // Nothing leaves the sandbox: the game's own pages load, anything else doesn't.
        val url = request.url
        return !(isGameUrl(url) || url.toString() == hostUrl)
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        val url = request.url
        if (request.method != "GET" && request.method != "HEAD") return refuse()
        if (url.toString() == hostUrl) return html(hostPage(), csp = false)
        if (!isGameUrl(url)) return refuse()
        val segments = url.pathSegments.orEmpty()
        if (segments.any { it == ".." || it == "." }) return notFound()
        var path = segments.joinToString("/")
        if (path.isEmpty() || url.path.orEmpty().endsWith("/")) path = if (path.isEmpty()) "index.html" else "$path/index.html"
        if (path == "webxdc.js") return respond("text/javascript; charset=utf-8", ByteArrayInputStream(shimSource.withMeta(shimMeta()).toByteArray()))
        val type = webxdcMimeType(path)
        if (!type.startsWith("text/html")) return archive.open(path)?.let { respond(type, it) } ?: notFound()
        val bytes = archive.file(path) ?: return notFound()
        // Pages get the guard first, before any of the game's own scripts.
        val page = bytes.decodeToString()
        val guard = "<script>" + pageGuardSource.withMeta(guardMeta()) + "</script>"
        val doctype = DOCTYPE.find(page)
        val body = if (doctype != null && doctype.range.first == page.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)) {
            page.substring(0, doctype.range.last + 1) + guard + page.substring(doctype.range.last + 1)
        } else {
            guard + page
        }
        return respond(type, ByteArrayInputStream(body.toByteArray()))
    }

    private fun isGameUrl(url: Uri) = url.scheme == "https" && url.host == "$gameId.$GAME_DOMAIN" && url.port == -1

    private fun guardMeta(): JSONObject {
        val save = session.save
        return JSONObject()
            .put("token", details.token)
            .put("parentOrigin", HOST_ORIGIN)
            .put("saveKey", saveSlot)
            .put("save", save?.data ?: JSONObject.NULL)
            .put("saveUpdated", save?.updated ?: 0)
            .put("base", "$origin/")
    }

    private fun shimMeta() = JSONObject()
        .put("token", details.token)
        .put("parentOrigin", HOST_ORIGIN)
        .put("selfAddr", details.selfAddr)
        .put("selfName", details.selfName)
        .put("maxSize", WEBXDC_MAX_UPDATE_SIZE)
        .put("realtimeMaxSize", WEBXDC_REALTIME_MAX_SIZE)

    /** The details, safe inside a script element. */
    private fun String.withMeta(meta: JSONObject) = replace("__XDC_META__", meta.toString().replace("<", "\\u003c"))

    /**
     * The host page: the game's frame, and the relay between it and Haven (`havenXdc`, given only to this page's
     * origin, never to the game's).
     */
    private fun hostPage(): String {
        val game = JSONObject.quote(origin)
        val token = JSONObject.quote(details.token)
        return """
            <!doctype html>
            <html><head><meta name="viewport" content="width=device-width, initial-scale=1">
            <style>html,body{margin:0;padding:0;height:100%;overflow:hidden;background:#000}
            iframe{border:0;width:100%;height:100%;display:block}</style></head>
            <body><iframe id="game" src="$origin/" allow="fullscreen; autoplay" referrerpolicy="no-referrer"
              sandbox="allow-scripts allow-same-origin allow-forms allow-pointer-lock"></iframe>
            <script>
            (function () {
              var GAME = $game, TOKEN = $token, frame = document.getElementById("game");
              function toBase64(bytes) {
                var text = "";
                for (var i = 0; i < bytes.length; i += 0x8000) text += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
                return btoa(text);
              }
              function fromBase64(text) {
                var binary = atob(text), bytes = new Uint8Array(binary.length);
                for (var i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
                return bytes;
              }
              window.addEventListener("message", function (e) {
                if (e.origin !== GAME || e.source !== frame.contentWindow) return;
                var d = e.data;
                if (!d || d.token !== TOKEN || typeof d.type !== "string") return;
                if (d.type === "xdc.rtSend") {
                  // A realtime packet's bytes don't survive JSON: they go as base64.
                  if (!(d.data instanceof Uint8Array)) return;
                  d = { type: d.type, token: d.token, data: toBase64(d.data) };
                }
                try { havenXdc.postMessage(JSON.stringify(d)); } catch (err) {}
              });
              havenXdc.onmessage = function (e) {
                var d;
                try { d = JSON.parse(e.data); } catch (err) { return; }
                if (d.type === "xdc.realtime") {
                  if (typeof d.data !== "string") return;
                  try { d.data = fromBase64(d.data); } catch (err) { return; }
                }
                d.token = TOKEN;
                frame.contentWindow.postMessage(d, GAME);
              };
            })();
            </script></body></html>
        """.trimIndent()
    }

    private fun html(text: String, csp: Boolean) = WebResourceResponse("text/html", "utf-8", ByteArrayInputStream(text.toByteArray())).apply {
        responseHeaders = if (csp) headers() else mapOf("X-Content-Type-Options" to "nosniff")
    }

    private fun respond(type: String, body: InputStream): WebResourceResponse {
        val mime = type.substringBefore(';').trim()
        val charset = type.substringAfter("charset=", "").takeIf { it.isNotEmpty() }
        return WebResourceResponse(mime, charset, 200, "OK", headers(), body)
    }

    private fun headers() = mapOf(
        "Content-Security-Policy" to CSP,
        "X-DNS-Prefetch-Control" to "off",
        "Referrer-Policy" to "same-origin",
        "X-Content-Type-Options" to "nosniff",
    )

    private fun refuse() = WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private fun notFound() = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private companion object {
        val DOCTYPE = Regex("<!doctype[^>]*>", RegexOption.IGNORE_CASE)
    }
}
