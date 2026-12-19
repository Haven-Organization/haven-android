/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Haven: the steps a bridge widget has taken inside itself (from its feed to a post, say), for Android's Back to undo them one
 * by one before it leaves the widget. The widget keeps them, with two actions of Haven's own in the widget API:
 * - fromWidget [STATE_ACTION]. First, once it has loaded, with `restore: true`: the answer has the `saved` kept from before, if
 *   any, as a widget that was left for another screen of the app is loaded anew when the user comes back to it. Then, whenever
 *   it changes, with `can_go_back` and `saved`, text of the widget's own.
 * - toWidget [BACK_ACTION]: go back a step. Answered with `handled`, false if there was none, and `can_go_back` after it.
 *
 * [saved] says what the user looked at, so it's only ever here, in memory, for as long as the widget's screen is in the back
 * stack: not in the app's saved state, which Android writes to disk.
 */
internal class WidgetBack {
    /** Whether Back is the widget's. */
    var canGoBack by mutableStateOf(false)
        private set

    private var saved: String? = null
    private val oneAtATime = Mutex()
    private var requestCount = 0
    private var request: Pair<String, CompletableDeferred<JSONObject>>? = null

    /** The widget's page is gone. Where it was is kept, for the next one. */
    fun onPageGone() {
        canGoBack = false
    }

    /** The widget's [STATE_ACTION], with [data]: the answer to it. */
    fun onState(data: JSONObject?): JSONObject {
        canGoBack = data?.optBoolean("can_go_back") == true
        if (data?.optBoolean("restore") == true) {
            return JSONObject().apply { saved?.let { put("saved", it) } }
        }
        saved = (data?.opt("saved") as? String)?.takeIf { it.length <= MAX_SAVED }
        return JSONObject()
    }

    /** The widget's [response] to a [BACK_ACTION]. */
    fun onAnswer(requestId: String, response: JSONObject?) {
        request?.takeIf { it.first == requestId }?.second?.complete(response ?: JSONObject())
    }

    /**
     * Has the widget go back a step, with [send] giving it the message, once it's done with the one before. False if Back
     * should leave the widget instead: it had no step to undo, or didn't answer, so one that's stuck doesn't keep the user.
     */
    suspend fun goBack(widgetId: String, timeout: Duration = 1.seconds, send: (JSONObject) -> Unit): Boolean = oneAtATime.withLock {
        if (!canGoBack) return false
        val id = "haven-back-${++requestCount}"
        val answer = CompletableDeferred<JSONObject>()
        request = id to answer
        send(
            JSONObject()
                .put("api", "toWidget")
                .put("action", BACK_ACTION)
                .put("requestId", id)
                .put("widgetId", widgetId)
                .put("data", JSONObject())
        )
        val response = withTimeoutOrNull(timeout) { answer.await() }
        request = null
        val handled = response?.optBoolean("handled") == true
        canGoBack = handled && response.optBoolean("can_go_back")
        handled
    }

    companion object {
        const val STATE_ACTION = "software.haven.back_state"
        const val BACK_ACTION = "software.haven.back"
        const val MAX_SAVED = 16 * 1024
    }
}
