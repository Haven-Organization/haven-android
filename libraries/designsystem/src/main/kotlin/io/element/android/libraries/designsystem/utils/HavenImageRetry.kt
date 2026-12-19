/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.designsystem.utils

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

/**
 * Tries a failed image again, a few times and further apart each time. An image asked for while the app is still
 * starting up (or offline) can fail, and Coil never asks for it again while it stays on screen, so it would stay on
 * its placeholder until the screen was opened again.
 *
 * Wrap the image in `key(retry.attempt) { … }` so each attempt is a new request, and call [failed] when it fails.
 */
@Stable
class ImageRetry internal constructor() {
    var attempt by mutableIntStateOf(0)
        private set

    private var failedAttempt by mutableIntStateOf(-1)

    /** The current attempt failed: try again after a while, unless it's been tried enough. */
    fun failed() {
        failedAttempt = attempt
    }

    @Composable
    internal fun RetryEffect() {
        val failed = failedAttempt
        LaunchedEffect(failed) {
            if (failed >= 0 && failed == attempt && attempt < MAX_RETRIES) {
                delay(FIRST_DELAY * (1 shl attempt))
                attempt++
            }
        }
    }

    private companion object {
        const val MAX_RETRIES = 5
        val FIRST_DELAY = 3.seconds
    }
}

/** An [ImageRetry] for the image of [model]: it starts over when [model] changes. */
@Composable
fun rememberImageRetry(model: Any?): ImageRetry {
    val retry = remember(model) { ImageRetry() }
    retry.RetryEffect()
    return retry
}
