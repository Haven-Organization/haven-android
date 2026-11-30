/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.areNavigationBarsVisible
import androidx.compose.foundation.layout.areStatusBarsVisible
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.widgets.impl.R
import io.element.android.features.widgets.impl.findActivity
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconButton
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TopAppBar
import kotlinx.coroutines.delay

/** How long a second Back has to come, which is how long a long toast shows. */
private const val BACK_AGAIN_MS = 3500L
private const val MENU_SHOWN_MS = 5000L

/** How long bars the user swiped in stay, for a window that hides them. */
private const val BARS_SHOWN_MS = 3000L

/**
 * Haven: a widget or game that has a window to itself. Back brings up a bar with what there is to do with it: once says so,
 * and again (soon enough) shows it, so that a stray swipe does nothing. A game hides the system's bars too.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PopoutFrame(
    title: String,
    icon: Bitmap?,
    hideSystemBars: Boolean,
    /** Something from the bar is open: it stays. */
    keepMenu: Boolean,
    onMenuShown: () -> Unit,
    onClose: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    var menuShown by remember { mutableStateOf(false) }
    val currentOnMenuShown by rememberUpdatedState(onMenuShown)
    val toasts = remember { PopoutToasts(context) }

    var announced by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!announced) toasts.show(R.string.popout_hint)
        announced = true
    }
    var lastBack by remember { mutableStateOf<Long?>(null) }
    BackHandler {
        val now = SystemClock.uptimeMillis()
        val last = lastBack
        when {
            menuShown -> menuShown = false
            last != null && now - last < BACK_AGAIN_MS -> {
                lastBack = null
                toasts.cancel()
                menuShown = true
                currentOnMenuShown()
            }
            else -> {
                lastBack = now
                toasts.show(R.string.popout_back_again)
            }
        }
    }
    LaunchedEffect(menuShown, keepMenu) {
        if (menuShown && !keepMenu) {
            delay(MENU_SHOWN_MS)
            menuShown = false
        }
    }
    SystemBars(hidden = hideSystemBars && !menuShown)

    Box(modifier.fillMaxSize().background(if (hideSystemBars) androidx.compose.ui.graphics.Color.Black else ElementTheme.colors.bgCanvasDefault)) {
        val insets = if (hideSystemBars) WindowInsets.displayCutout.union(WindowInsets.ime) else WindowInsets.safeDrawing
        Box(Modifier.fillMaxSize().windowInsetsPadding(insets)) { content() }
        if (menuShown) {
            // A tap outside the bar hides it
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { menuShown = false } })
        }
        // Always there, out of sight: what's opened from it goes on when it's hidden
        val shown by animateFloatAsState(if (menuShown) 1f else 0f, label = "popoutMenu")
        var height by remember { mutableFloatStateOf(0f) }
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .onSizeChanged { height = it.height.toFloat() }
                .graphicsLayer {
                    translationY = -height * (1f - shown)
                    alpha = if (shown > 0f) 1f else 0f
                }
                .then(if (menuShown) Modifier else Modifier.clearAndSetSemantics { })
        ) {
            TopAppBar(
                titleStr = title,
                navigationIcon = {
                    icon?.let {
                        Image(
                            bitmap = remember(it) { it.asImageBitmap() },
                            contentDescription = null,
                            modifier = Modifier.padding(start = 12.dp, end = 8.dp).size(32.dp).clip(RoundedCornerShape(8.dp)),
                        )
                    }
                },
                actions = {
                    actions()
                    IconButton(onClick = onClose) {
                        Icon(CompoundIcons.Close(), contentDescription = stringResource(R.string.popout_close))
                    }
                },
            )
        }
    }
}

private class PopoutToasts(private val context: Context) {
    private var toast: Toast? = null

    fun show(text: Int) {
        cancel()
        toast = Toast.makeText(context, text, Toast.LENGTH_LONG).also { it.show() }
    }

    fun cancel() {
        toast?.cancel()
        toast = null
    }
}

/**
 * Hides the system's bars, while [hidden]. Gestures work as ever meanwhile, Back too: in the other mode for it, the first
 * swipe only shows the bars. In this one they stay once swiped in, so they're hidden again after a while.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SystemBars(hidden: Boolean) {
    val activity = LocalContext.current.findActivity() ?: return
    val visible = WindowInsets.areStatusBarsVisible || WindowInsets.areNavigationBarsVisible
    val wasHidden = remember { booleanArrayOf(false) }
    LaunchedEffect(hidden, visible) {
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        if (hidden) {
            if (!visible) return@LaunchedEffect
            if (wasHidden[0]) delay(BARS_SHOWN_MS)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            controller.hide(WindowInsetsCompat.Type.systemBars())
            wasHidden[0] = true
        } else {
            wasHidden[0] = false
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

private const val TASK_ICON_SIZE = 192

/** An app's icon, as the app switcher takes it. Pixel art stays sharp. */
internal fun taskIcon(icon: Bitmap): Bitmap =
    Bitmap.createScaledBitmap(icon, TASK_ICON_SIZE, TASK_ICON_SIZE, maxOf(icon.width, icon.height) > 64)

/** An icon for an app without one: the first letter of its name. */
internal fun letterTaskIcon(name: String): Bitmap {
    val bitmap = Bitmap.createBitmap(TASK_ICON_SIZE, TASK_ICON_SIZE, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val size = TASK_ICON_SIZE.toFloat()
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = Color.rgb(0x10, 0x5c, 0x64)
    canvas.drawRoundRect(RectF(0f, 0f, size, size), size / 5, size / 5, paint)
    val letter = name.trim().let { if (it.isEmpty()) "?" else it.substring(0, it.offsetByCodePoints(0, 1)).uppercase() }
    paint.color = Color.WHITE
    paint.textSize = size * 0.55f
    paint.textAlign = Paint.Align.CENTER
    val bounds = Rect()
    paint.getTextBounds(letter, 0, letter.length, bounds)
    canvas.drawText(letter, size / 2, size / 2 - bounds.exactCenterY(), paint)
    return bitmap
}

/** In place of an app that's running in a window of its own. */
@Composable
internal fun OpenElsewhere(onShow: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.popout_elsewhere), textAlign = TextAlign.Center, color = ElementTheme.colors.textSecondary)
        Button(text = stringResource(R.string.popout_show), onClick = onShow)
    }
}
