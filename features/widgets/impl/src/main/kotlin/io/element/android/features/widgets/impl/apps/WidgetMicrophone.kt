/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.webkit.PermissionRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import io.element.android.features.social.api.AppChoice
import io.element.android.features.social.api.HavenAppPrompts
import io.element.android.features.social.api.widgetOrigin
import io.element.android.features.widgets.impl.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Haven: answers a widget's requests for the microphone. Only [origin], the site of a bundled widget that may, gets it, and
 * only once the user has agreed, which holds for as long as the widget is open. Nothing else is ever granted.
 */
internal class WidgetMicrophone(
    private val context: Context,
    private val scope: CoroutineScope,
    private val name: String,
    private val origin: String?,
    private val prompts: HavenAppPrompts,
    /** An app's remembered answer, if it's an app's. */
    private val memory: Memory?,
    private val askAndroid: suspend () -> Boolean,
) {
    /** What the user told the app to remember for its site, on this device. */
    interface Memory {
        fun get(origin: String): Boolean?
        fun set(origin: String, allowed: Boolean)
    }

    private var allowed: Boolean? = origin?.let { memory?.get(it) }
    private var asking = false

    /** The request being asked about: one at a time. */
    private var current: PermissionRequest? = null

    fun onRequest(request: PermissionRequest) {
        val isOurs = origin != null &&
            widgetOrigin(request.origin?.toString()) == origin &&
            request.resources.contentEquals(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
        when {
            !isOurs || allowed == false || asking -> request.deny()
            allowed == true && hasPermission() -> request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
            else -> {
                asking = true
                current = request
                scope.launch {
                    val yes = try {
                        (allowed == true || askUser()) && (hasPermission() || askAndroid())
                    } finally {
                        asking = false
                    }
                    allowed = yes
                    // Canceled meanwhile: there's nothing to answer
                    if (current !== request) return@launch
                    current = null
                    if (yes) request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) else request.deny()
                }
            }
        }
    }

    fun onCanceled(request: PermissionRequest) {
        if (current === request) current = null
    }

    private fun hasPermission() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private suspend fun askUser(): Boolean {
        val title = context.getString(R.string.widgets_microphone_title, name)
        val text = context.getString(R.string.widgets_microphone_text, name, origin?.substringAfter("://").orEmpty())
        val allow = AppChoice(true, context.getString(R.string.widgets_allow), primary = true)
        if (memory == null || origin == null) return prompts.choose(title, text, listOf(allow), wait = true) == true
        val answer = prompts.chooseRemembering(
            title,
            text,
            listOf(allow, AppChoice(false, context.getString(R.string.widgets_deny))),
            context.getString(R.string.app_permissions_remember),
            wait = true,
        )
        if (answer != null && answer.remember) memory.set(origin, answer.value)
        return answer?.value == true
    }
}

@Composable
internal fun rememberWidgetMicrophone(name: String, origin: String?, prompts: HavenAppPrompts, memory: WidgetMicrophone.Memory?): WidgetMicrophone {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pending = remember { PendingAnswer() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { pending.answer?.complete(it) }
    DisposableEffect(Unit) {
        onDispose { pending.answer?.cancel() }
    }
    return remember(name, origin) {
        WidgetMicrophone(context, scope, name, origin, prompts, memory) {
            val answer = CompletableDeferred<Boolean>()
            pending.answer = answer
            launcher.launch(Manifest.permission.RECORD_AUDIO)
            answer.await()
        }
    }
}

private class PendingAnswer {
    var answer: CompletableDeferred<Boolean>? = null
}
