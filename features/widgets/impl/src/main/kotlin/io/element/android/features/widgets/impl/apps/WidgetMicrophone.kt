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
    private val askAndroid: suspend () -> Boolean,
) {
    private var allowed: Boolean? = null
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

    private suspend fun askUser(): Boolean = prompts.choose(
        context.getString(R.string.widgets_microphone_title, name),
        context.getString(R.string.widgets_microphone_text, name, origin?.substringAfter("://").orEmpty()),
        listOf(AppChoice(true, context.getString(R.string.widgets_allow), primary = true)),
        wait = true,
    ) == true
}

@Composable
internal fun rememberWidgetMicrophone(name: String, origin: String?, prompts: HavenAppPrompts): WidgetMicrophone {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pending = remember { PendingAnswer() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { pending.answer?.complete(it) }
    DisposableEffect(Unit) {
        onDispose { pending.answer?.cancel() }
    }
    return remember(name, origin) {
        WidgetMicrophone(context, scope, name, origin, prompts) {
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
