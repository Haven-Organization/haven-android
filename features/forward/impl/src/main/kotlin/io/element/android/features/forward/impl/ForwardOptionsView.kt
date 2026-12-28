/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.forward.impl

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.libraries.designsystem.theme.components.Checkbox
import io.element.android.libraries.designsystem.theme.components.Text

/** Haven: the Forward screen's options for [content] (see [ForwardContent]), like Haven Desktop's Forward dialog. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ForwardOptionsView(
    content: ForwardContent,
    includeBody: Boolean,
    includeAttachment: Boolean,
    includeOther: Boolean,
    onToggleBody: () -> Unit,
    onToggleAttachment: () -> Unit,
    onToggleOther: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        if (content.hasAttachmentChoice) {
            // Each can't be left out while the other is
            Option(stringResource(R.string.haven_forward_body), includeBody, enabled = includeAttachment, onToggle = onToggleBody)
            Option(
                text = stringResource(
                    when (content.msgtype) {
                        "m.image" -> R.string.haven_forward_image
                        "m.video" -> R.string.haven_forward_video
                        "m.audio" -> R.string.haven_forward_audio
                        else -> R.string.haven_forward_file
                    }
                ),
                checked = includeAttachment,
                enabled = includeBody,
                onToggle = onToggleAttachment,
            )
        }
        if (content.extraKeys.isNotEmpty()) {
            Option(stringResource(R.string.haven_forward_other), includeOther, enabled = true, onToggle = onToggleOther)
        }
    }
}

@Composable
private fun Option(text: String, checked: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(shape)
            .border(1.dp, ElementTheme.colors.borderInteractiveSecondary, shape)
            .clickable(enabled = enabled, onClick = onToggle)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(start = 4.dp, end = 16.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(text, style = ElementTheme.typography.fontBodyMdMedium, color = ElementTheme.colors.textPrimary)
    }
}
