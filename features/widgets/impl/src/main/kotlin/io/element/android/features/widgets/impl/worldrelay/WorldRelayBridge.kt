/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.worldrelay

import android.webkit.WebView
import androidx.annotation.UiThread
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import timber.log.Timber
import java.io.IOException
import java.nio.ByteBuffer

private const val TEXT_MAX = 1024 * 1024
private const val HEADER_MAX = 64 * 1024
private const val UPLOAD_MAX = 51 * 1024 * 1024
private const val QUEUE = 4096
private const val FILE_TIMEOUT_MS = 60_000L

/** What's sent with a file: how long its header is, the header, and the file. */
internal object RelayFrame {
    class Frame(val header: JsonObject, val data: RelayData)

    /** Reads the file straight into the message. */
    fun encode(header: JsonObject, media: Media): ByteArray {
        val json = header.toString().toByteArray()
        val bytes = ByteArray(Math.toIntExact(4L + json.size + media.size))
        ByteBuffer.wrap(bytes).putInt(json.size).put(json)
        media.readInto(bytes, 4 + json.size)
        return bytes
    }

    fun decode(bytes: ByteArray): Frame? {
        if (bytes.size < 4) return null
        val length = ByteBuffer.wrap(bytes).getInt()
        if (length !in 1..HEADER_MAX || length > bytes.size - 4) return null
        val header = parse(bytes.decodeToString(4, 4 + length)) ?: return null
        return Frame(header, RelayData(bytes, 4 + length))
    }

    fun parse(text: String): JsonObject? = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
}

/**
 * Between the page the app's frame is in and the [WorldRelayHost]. That page is Haven's own (see [script]): it checks that what
 * comes from the frame is from that frame, on that site, and hands the app a MessagePort, which no other page gets. It also
 * keeps the app from sending more than is dealt with. The interface to Haven is only given to the page's own origin, which
 * nothing on the web can have, and only as the main frame.
 */
internal class WorldRelayBridge(private val host: WorldRelayHost, private val relayHost: String) {
    private val incoming = Channel<Any>(QUEUE)
    private val out = Channel<RelayMessage>(QUEUE)
    private val files = Channel<RelayMessage.ForApp>(QUEUE)

    /** The page has got the last file: one at a time, as each is in memory on its way. */
    private val taken = Channel<Unit>(Channel.CONFLATED)
    private var proxy: JavaScriptReplyProxy? = null

    @UiThread
    fun attach(webView: WebView, pageOrigin: String) {
        WebViewCompat.addWebMessageListener(webView, LISTENER, setOf(pageOrigin)) { _, message, _, isMainFrame, replyProxy ->
            if (isMainFrame) {
                proxy = replyProxy
                val content: Any? = when (message.type) {
                    WebMessageCompat.TYPE_ARRAY_BUFFER -> message.arrayBuffer.takeIf { it.size <= UPLOAD_MAX }
                    else -> message.data?.takeIf { it.length <= TEXT_MAX }
                }
                if (content != null && incoming.trySend(content).isFailure) host.fail()
            }
        }
    }

    /** Passes messages on, in order, until it's stopped. */
    suspend fun run() = coroutineScope {
        launch(Dispatchers.Default) { for (message in incoming) onMessage(message) }
        launch {
            for (message in out) {
                val text = withContext(Dispatchers.Default) { encoded(message).toString() }
                proxy?.postMessage(text)
            }
        }
        launch {
            for (message in files) sendFile(message)
        }
    }

    private suspend fun sendFile(message: RelayMessage.ForApp) {
        val bytes = try {
            withContext(Dispatchers.IO) { RelayFrame.encode(encoded(message), message.media!!) }
        } catch (e: IOException) {
            Timber.w("World relay: a file has gone (${e.javaClass.simpleName})")
            queue(RelayMessage.ForApp(message.connection, unavailable(message.message)))
            return
        }
        taken.tryReceive()
        proxy?.postMessage(bytes)
        withTimeoutOrNull(FILE_TIMEOUT_MS) { taken.receive() }
    }

    private fun unavailable(answer: JsonObject): JsonObject = buildJsonObject {
        answer["id"]?.let { put("id", it) }
        put(
            "error",
            buildJsonObject {
                put("errcode", "M_UNKNOWN")
                put("error", "Request failed")
                put("status", 500)
            }
        )
    }

    fun stop() {
        host.stop()
        incoming.close()
        out.close()
        files.close()
    }

    fun queue(message: RelayMessage) {
        val sent = if (message is RelayMessage.ForApp && message.media != null) files.trySend(message) else out.trySend(message)
        // The page isn't keeping up
        if (sent.isFailure && !sent.isClosed) host.fail()
    }

    private fun encoded(message: RelayMessage): JsonObject = buildJsonObject {
        when (message) {
            RelayMessage.Asking -> put("t", "asking")
            RelayMessage.Refused -> put("t", "refused")
            is RelayMessage.Connected -> {
                put("t", "connected")
                put("c", message.connection)
            }
            is RelayMessage.ForApp -> {
                put("t", "message")
                put("c", message.connection)
                put("m", message.message)
                message.media?.let { put("type", it.type) }
            }
        }
    }

    private fun onMessage(message: Any) {
        if (message is ByteArray) {
            val frame = RelayFrame.decode(message) ?: return
            onRequest(frame.header, frame.data)
            return
        }
        val json = RelayFrame.parse(message as String) ?: return
        when (json["t"].textOrNull()) {
            "hello" -> host.hello(json["version"].numberOrNull()?.toInt(), relayHost)
            "loaded" -> host.frameLoaded()
            "taken" -> taken.trySend(Unit)
            "request" -> onRequest(json, null)
        }
    }

    private fun onRequest(json: JsonObject, data: RelayData?) {
        val connection = json["c"].numberOrNull()?.toInt() ?: return
        val id = (json["id"] as? JsonPrimitive)?.takeIf { it.numberOrNull() != null } ?: return
        val action = json["action"].textOrNull() ?: return
        host.request(connection, id, action, json["params"] as? JsonObject ?: JsonObject(emptyMap()), data)
    }

    companion object {
        const val LISTENER = "havenWorldRelay"

        val isSupported: Boolean
            get() = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)

        /** The page's script, where `frame` is the app's and [origin] its site. A JSON copy of what the app sends is all that's passed on. */
        fun script(origin: String): String = """
            (function () {
              var ORIGIN = ${JsonPrimitive(origin)}, API = 'software.haven.world_relay', VERSION = 1, MAX = 900000;
              // What the app has asked for and not been answered: so many at once, and only one file sent
              var MAX_WAITING = 2500, MAX_WAITING_LENGTH = 4000000, hellos = 0;
              var port = null, connection = 0, waiting = new Map(), waitingLength = 0, uploading = false;
              function toFrame(type, ports) {
                frame.contentWindow.postMessage({ api: API, type: type, version: VERSION }, ORIGIN, ports || []);
              }
              function tell(message) { $LISTENER.postMessage(JSON.stringify(message)); }
              function end() {
                if (port) port.close();
                port = null;
                connection = 0;
                waiting = new Map();
                waitingLength = 0;
                uploading = false;
              }
              function answered(id) {
                var request = waiting.get(id);
                if (!request) return;
                waiting.delete(id);
                waitingLength -= request.length;
                if (request.file) uploading = false;
              }
              frame.addEventListener('load', function () {
                end();
                tell({ t: 'loaded' });
              });
              window.addEventListener('message', function (e) {
                if (e.source !== frame.contentWindow || e.origin !== ORIGIN) return;
                var d = e.data;
                if (!d || typeof d !== 'object' || d.api !== API || d.type !== 'hello') return;
                // A few, and then one a second
                if (hellos >= 5) return;
                hellos++;
                setTimeout(function () { hellos--; }, 5000);
                tell({ t: 'hello', version: typeof d.version === 'number' ? d.version : 0 });
              });
              function fromApp(d, p, c) {
                if (!d || typeof d !== 'object' || typeof d.id !== 'number' || typeof d.action !== 'string') return;
                function fail() {
                  p.postMessage({ id: d.id, error: { errcode: 'M_INVALID_PARAM', error: 'Bad request', status: 400 } });
                }
                function busy() {
                  p.postMessage({ id: d.id, error: { errcode: 'M_LIMIT_EXCEEDED', error: 'Too many requests', status: 429 } });
                }
                if (waiting.has(d.id)) return fail();
                try {
                  var params = d.params && typeof d.params === 'object' ? d.params : {}, data = null;
                  if (d.action === 'media.upload' && params.data instanceof ArrayBuffer) {
                    data = params.data;
                    params = { name: params.name, type: params.type };
                  }
                  var text = JSON.stringify({ t: 'request', c: c, id: d.id, action: d.action, params: params });
                  if (text.length > MAX) return fail();
                  if (waiting.size >= MAX_WAITING || waitingLength + text.length > MAX_WAITING_LENGTH) return busy();
                  if (!data) {
                    waiting.set(d.id, { length: text.length });
                    waitingLength += text.length;
                    $LISTENER.postMessage(text);
                    return;
                  }
                  if (uploading) return busy();
                  var head = new TextEncoder().encode(text);
                  if (head.length > 60000 || data.byteLength > 50 * 1024 * 1024) return fail();
                  waiting.set(d.id, { length: text.length, file: true });
                  waitingLength += text.length;
                  uploading = true;
                  var all = new Uint8Array(4 + head.length + data.byteLength);
                  new DataView(all.buffer).setUint32(0, head.length);
                  all.set(head, 4);
                  all.set(new Uint8Array(data), 4 + head.length);
                  $LISTENER.postMessage(all.buffer);
                } catch (err) {
                  fail();
                }
              }
              function connect(c) {
                end();
                var channel = new MessageChannel(), p = channel.port1;
                port = p;
                connection = c;
                p.onmessage = function (e) { if (port === p) fromApp(e.data, p, c); };
                toFrame('connected', [channel.port2]);
              }
              $LISTENER.onmessage = function (e) {
                var m, data = null;
                if (typeof e.data === 'string') {
                  m = JSON.parse(e.data);
                } else {
                  var length = new DataView(e.data).getUint32(0);
                  m = JSON.parse(new TextDecoder().decode(new Uint8Array(e.data, 4, length)));
                  data = e.data.slice(4 + length);
                  tell({ t: 'taken' });
                }
                if (m.t === 'connected') connect(m.c);
                else if (m.t === 'asking') toFrame('asking');
                else if (m.t === 'refused') {
                  end();
                  toFrame('refused');
                } else if (m.t === 'message' && port && m.c === connection) {
                  if (typeof m.m.id === 'number') answered(m.m.id);
                  if (data) {
                    m.m.result = { data: data, type: m.type };
                    port.postMessage(m.m, [data]);
                  } else {
                    port.postMessage(m.m);
                  }
                }
              };
            })();
        """.trimIndent()
    }
}
