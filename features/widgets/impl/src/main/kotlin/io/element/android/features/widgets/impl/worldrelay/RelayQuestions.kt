/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.worldrelay

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.libraries.designsystem.theme.components.Checkbox
import io.element.android.libraries.designsystem.theme.components.SimpleAlertDialogContent
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.ui.strings.CommonStrings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val WAIT_MS = 1000L

/** The world relay's questions, shown by [RelayQuestionHost]: one at a time, taken away when nobody waits for the answer. */
@Stable
internal class RelayQuestions {
    internal class Asked(val question: RelayQuestion, val answer: CompletableDeferred<RelayAnswer?>)

    internal var current by mutableStateOf<Asked?>(null)
    private val one = Mutex()

    suspend fun ask(question: RelayQuestion): RelayAnswer? = one.withLock {
        val asked = Asked(question, CompletableDeferred())
        withContext(Dispatchers.Main.immediate) {
            current = asked
            try {
                asked.answer.await()
            } finally {
                current = null
            }
        }
    }
}

/**
 * The question is over the app, which can't answer it, and takes no yes for a moment, so a tap meant for the game isn't one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RelayQuestionHost(questions: RelayQuestions) {
    val asked = questions.current ?: return
    key(asked) {
        val question = asked.question
        var ready by remember { mutableStateOf(false) }
        var remembered by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            delay(WAIT_MS)
            ready = true
        }
        fun answer(confirmed: Boolean) {
            asked.answer.complete(RelayAnswer(confirmed, remembered))
        }
        BasicAlertDialog(onDismissRequest = { answer(false) }) {
            // Not through another app's window over it
            val view = LocalView.current
            SideEffect { view.rootView.filterTouchesWhenObscured = true }
            SimpleAlertDialogContent(
                title = question.title,
                submitText = question.confirmLabel,
                onSubmitClick = { if (ready) answer(true) },
                cancelText = question.cancelLabel ?: stringResource(CommonStrings.action_cancel),
                onCancelClick = { answer(false) },
                destructiveSubmit = question.danger,
                enabled = ready,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = question.message,
                        style = ElementTheme.typography.fontBodyMdRegular,
                        color = ElementTheme.colors.textPrimary,
                        modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    )
                    question.rememberLabel?.let { label ->
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { remembered = !remembered },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = remembered, onCheckedChange = { remembered = it })
                            Text(label, style = ElementTheme.typography.fontBodyMdRegular)
                        }
                    }
                }
            }
        }
    }
}
