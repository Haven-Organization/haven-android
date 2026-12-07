/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

@file:OptIn(ExperimentalTestApi::class)

package io.element.android.libraries.textcomposer

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.AndroidComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.textcomposer.model.MessageComposerMode
import io.element.android.libraries.textcomposer.model.VoiceMessageState
import io.element.android.libraries.textcomposer.model.aTextEditorStateMarkdown
import io.element.android.libraries.ui.strings.CommonStrings
import io.element.android.tests.testutils.robolectric.RobolectricTest
import io.element.android.wysiwyg.display.TextDisplay
import org.junit.Test

/** Haven: the composer's options for Social's post composer and the sticker picker. */
class HavenTextComposerOptionsTest : RobolectricTest() {
    @Test
    fun `the composer has the stock buttons unless told otherwise`() = runAndroidComposeUiTest {
        setTextComposer()
        onNodeWithContentDescription(getString(R.string.rich_text_editor_a11y_add_attachment)).assertIsDisplayed()
        onNodeWithContentDescription(getString(CommonStrings.a11y_voice_message_record)).assertIsDisplayed()
        onNodeWithContentDescription(getString(chat.schildi.lib.R.string.haven_send_sticker)).assertDoesNotExist()
    }

    @Test
    fun `the attachments and send buttons can be left out, for a screen that has its own`() = runAndroidComposeUiTest {
        setTextComposer(showAttachmentButton = false, showEndButton = false)
        onNodeWithContentDescription(getString(R.string.rich_text_editor_a11y_add_attachment)).assertDoesNotExist()
        onNodeWithContentDescription(getString(CommonStrings.a11y_voice_message_record)).assertDoesNotExist()
    }

    @Test
    fun `the sticker button, beside the emoji one, opens the sticker picker`() = runAndroidComposeUiTest {
        var opened = 0
        setTextComposer(onAddEmoji = {}, onAddSticker = { opened++ })
        onNodeWithContentDescription(getString(chat.schildi.lib.R.string.haven_send_sticker)).performClick()
        assertThat(opened).isEqualTo(1)
    }

    @Test
    fun `the placeholder can be the screen's own`() = runAndroidComposeUiTest {
        setTextComposer(placeholderOverride = "What's happening?")
        // The text box is an EditText, its placeholder the hint
        waitForIdle()
        assertThat(editTexts(activity!!.window.decorView).map { it.hint?.toString() }).contains("What's happening?")
    }

    private fun editTexts(view: View): List<EditText> = when (view) {
        is EditText -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { editTexts(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun AndroidComposeUiTest<ComponentActivity>.getString(resId: Int): String = activity!!.getString(resId)

    private fun AndroidComposeUiTest<ComponentActivity>.setTextComposer(
        showAttachmentButton: Boolean = true,
        showEndButton: Boolean = true,
        onAddEmoji: (() -> Unit)? = null,
        onAddSticker: (() -> Unit)? = null,
        placeholderOverride: String? = null,
    ) {
        setContent {
            TextComposer(
                state = aTextEditorStateMarkdown(initialText = "", initialFocus = true),
                voiceMessageState = VoiceMessageState.Idle,
                composerMode = MessageComposerMode.Normal,
                onRequestFocus = {},
                onSendMessage = {},
                onResetComposerMode = {},
                onAddAttachment = {},
                onDismissTextFormatting = {},
                onVoiceRecorderEvent = {},
                onVoicePlayerEvent = {},
                onSendVoiceMessage = {},
                onDeleteVoiceMessage = {},
                onError = {},
                onTyping = {},
                onReceiveSuggestion = {},
                onSelectRichContent = null,
                resolveMentionDisplay = { _, _ -> TextDisplay.Plain },
                resolveAtRoomMentionDisplay = { TextDisplay.Plain },
                onAddEmoji = onAddEmoji,
                onAddSticker = onAddSticker,
                showEndButton = showEndButton,
                placeholderOverride = placeholderOverride,
                showAttachmentButton = showAttachmentButton,
            )
        }
    }
}
