/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.libraries.designsystem.components.avatar.Avatar
import io.element.android.libraries.designsystem.components.avatar.AvatarSize
import io.element.android.libraries.designsystem.components.avatar.AvatarType
import io.element.android.libraries.designsystem.components.button.BackButton
import io.element.android.libraries.designsystem.components.list.SwitchListItem
import io.element.android.libraries.designsystem.preview.ElementPreview
import io.element.android.libraries.designsystem.preview.PreviewsDayNight
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconButton
import io.element.android.libraries.designsystem.theme.components.Scaffold
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextField
import io.element.android.libraries.designsystem.theme.components.TopAppBar
import io.element.android.libraries.matrix.api.room.NewDmEncryptionPolicy
import io.element.android.libraries.matrix.api.user.MatrixUser
import io.element.android.libraries.matrix.ui.R
import io.element.android.libraries.matrix.ui.model.getAvatarData
import io.element.android.libraries.matrix.ui.model.getBestName
import io.element.android.libraries.ui.strings.CommonStrings

/**
 * Haven: the screen for a DM that doesn't exist yet, like Haven web's "local room".
 * Nothing is created on the server until the first message is sent with [onSend].
 *
 * @param initialEncrypted the encryption choice to start from, or null to start from [encryptionPolicy].
 */
@Composable
fun HavenNewDmView(
    matrixUser: MatrixUser,
    encryptionPolicy: NewDmEncryptionPolicy,
    canChooseOnlyOwner: Boolean,
    initialOnlyOwner: Boolean,
    initialDraft: String,
    initialEncrypted: Boolean?,
    sendFailed: Boolean,
    onSend: (message: String, isEncrypted: Boolean, onlyOwner: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        HavenNewDmContent(
            matrixUser = matrixUser,
            encryptionPolicy = encryptionPolicy,
            canChooseOnlyOwner = canChooseOnlyOwner,
            initialOnlyOwner = initialOnlyOwner,
            initialDraft = initialDraft,
            initialEncrypted = initialEncrypted,
            sendFailed = sendFailed,
            onSend = onSend,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun HavenNewDmContent(
    matrixUser: MatrixUser,
    encryptionPolicy: NewDmEncryptionPolicy,
    canChooseOnlyOwner: Boolean,
    initialOnlyOwner: Boolean,
    initialDraft: String,
    initialEncrypted: Boolean?,
    sendFailed: Boolean,
    onSend: (message: String, isEncrypted: Boolean, onlyOwner: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val name = matrixUser.getBestName()
    val messageState = rememberTextFieldState(initialDraft)
    val message = messageState.text.toString()
    var onlyOwner by rememberSaveable { mutableStateOf(canChooseOnlyOwner && initialOnlyOwner) }
    var encryptedChoice by rememberSaveable { mutableStateOf(initialEncrypted ?: encryptionPolicy.initialValue(initialOnlyOwner)) }
    val lockedEncryption = encryptionPolicy.lockedValue(onlyOwner)
    val encrypted = lockedEncryption ?: encryptedChoice
    val canSend = message.isNotBlank()

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                titleStr = name,
                navigationIcon = { BackButton(onClick = onDismiss) },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .navigationBarsPadding(),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Avatar(
                    avatarData = matrixUser.getAvatarData(AvatarSize.DmCreationConfirmation),
                    avatarType = AvatarType.User,
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    text = name,
                    style = ElementTheme.typography.fontHeadingMdBold,
                    color = ElementTheme.colors.textPrimary,
                    textAlign = TextAlign.Center,
                )
                if (matrixUser.displayName != null) {
                    Text(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        text = matrixUser.userId.value,
                        style = ElementTheme.typography.fontBodyMdRegular,
                        color = ElementTheme.colors.textSecondary,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    text = stringResource(R.string.haven_new_dm_invite_hint, name),
                    style = ElementTheme.typography.fontBodyMdRegular,
                    color = ElementTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
                if (sendFailed) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        text = stringResource(R.string.haven_new_dm_send_failed),
                        style = ElementTheme.typography.fontBodyMdRegular,
                        color = ElementTheme.colors.textCriticalPrimary,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(modifier = Modifier.height(24.dp))
                SwitchListItem(
                    headline = stringResource(R.string.haven_new_dm_encryption),
                    value = encrypted,
                    onChange = { encryptedChoice = it },
                    enabled = lockedEncryption == null,
                    supportingText = stringResource(
                        when {
                            encryptionPolicy.isForcedOn(onlyOwner) -> R.string.haven_new_dm_encryption_forced
                            encryptionPolicy.forceDisabled || !encryptionPolicy.defaultOn -> R.string.haven_new_dm_encryption_disabled
                            else -> R.string.haven_new_dm_encryption_default
                        }
                    ),
                )
                if (canChooseOnlyOwner) {
                    SwitchListItem(
                        headline = stringResource(R.string.haven_new_dm_only_owner),
                        value = onlyOwner,
                        onChange = { onlyOwner = it },
                        supportingText = stringResource(R.string.haven_new_dm_only_owner_help),
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextField(
                    modifier = Modifier.weight(1f),
                    state = messageState,
                    placeholder = stringResource(R.string.haven_new_dm_message_placeholder),
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                )
                IconButton(
                    onClick = { onSend(message, encrypted, onlyOwner) },
                    enabled = canSend,
                ) {
                    Icon(
                        imageVector = CompoundIcons.SendSolid(),
                        contentDescription = stringResource(CommonStrings.action_send),
                        tint = if (canSend) ElementTheme.colors.iconAccentTertiary else ElementTheme.colors.iconDisabled,
                    )
                }
            }
        }
    }
}

@PreviewsDayNight
@Composable
internal fun HavenNewDmViewPreview(@PreviewParameter(HavenNewDmPreviewParam::class) state: HavenNewDmPreviewState) = ElementPreview {
    HavenNewDmContent(
        matrixUser = aMatrixUser(),
        encryptionPolicy = state.policy,
        canChooseOnlyOwner = state.canChooseOnlyOwner,
        initialOnlyOwner = state.onlyOwner,
        initialDraft = state.draft,
        initialEncrypted = null,
        sendFailed = state.sendFailed,
        onSend = { _, _, _ -> },
        onDismiss = {},
    )
}

data class HavenNewDmPreviewState(
    val policy: NewDmEncryptionPolicy = NewDmEncryptionPolicy(),
    val canChooseOnlyOwner: Boolean = true,
    val onlyOwner: Boolean = false,
    val draft: String = "",
    val sendFailed: Boolean = false,
)

class HavenNewDmPreviewParam : PreviewParameterProvider<HavenNewDmPreviewState> {
    override val values = sequenceOf(
        HavenNewDmPreviewState(),
        HavenNewDmPreviewState(policy = NewDmEncryptionPolicy(defaultOn = false), onlyOwner = true, draft = "Hello!"),
        HavenNewDmPreviewState(policy = NewDmEncryptionPolicy(forcedOnForTrustedPrivate = true, forcedOnForPrivate = true), sendFailed = true),
        HavenNewDmPreviewState(canChooseOnlyOwner = false),
    )
}
