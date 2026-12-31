package com.phequals7.muesli.ui.dashboard.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.summaries.ChatGptAuthManager
import com.phequals7.muesli.summaries.ChatGptDeviceCode
import com.phequals7.muesli.summaries.CustomLlmDraft
import com.phequals7.muesli.summaries.CustomLlmEndpoint
import com.phequals7.muesli.summaries.CustomLlmFormat
import com.phequals7.muesli.summaries.CustomLlmHeaders
import com.phequals7.muesli.summaries.CustomLlmRequestHeader
import com.phequals7.muesli.summaries.SecretStore
import com.phequals7.muesli.summaries.SummaryBackend
import com.phequals7.muesli.summaries.SummaryModelPreset
import com.phequals7.muesli.summaries.SummaryPreferences
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliPrimaryButton
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import com.phequals7.muesli.ui.components.muesliPressable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Reusable AI summary provider configuration section shared by Settings and Onboarding.
 *
 * Supports all 5 backends (`ChatGPT`, `OpenRouter`, `OpenAI API`, `Anthropic`, `Custom LLM`),
 * encrypted secret storage via [SecretStore], Codex device-code ChatGPT sign-in dialog,
 * and atomic draft editing for Custom LLM endpoints/headers.
 *
 * Uses a plain `Column` (no nested scroll container) so it embeds safely inside both
 * `LazyColumn` and `verticalScroll` layouts.
 */
@Composable
fun SummarySettingsSection(
    store: SharedStore,
    showMasterToggle: Boolean = true,
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val colors = MuesliTheme.colors
    val scope = rememberCoroutineScope()

    val summaryPrefs = remember(appContext) { SummaryPreferences(appContext) }
    val secretStore = remember(appContext) { SecretStore(appContext) }
    val authManager = remember(appContext) { ChatGptAuthManager(appContext) }

    var summariesEnabled by remember { mutableStateOf(store.summariesEnabled) }
    var backend by remember { mutableStateOf(summaryPrefs.backend) }
    var isSignedIn by remember { mutableStateOf(authManager.isAuthenticated) }

    // Device-code sign-in state
    var signInJob by remember { mutableStateOf<Job?>(null) }
    var showDeviceDialog by remember { mutableStateOf(false) }
    var activeDeviceCode by remember { mutableStateOf<ChatGptDeviceCode?>(null) }
    var signInError by remember { mutableStateOf<String?>(null) }

    // Per-backend model & API key state (for non-Custom backends)
    var selectedModel by remember(backend) { mutableStateOf(summaryPrefs.getModel(backend)) }
    var apiKeyInput by remember(backend) {
        mutableStateOf(
            if (backend == SummaryBackend.CHATGPT || backend == SummaryBackend.CUSTOM_LLM) {
                ""
            } else {
                secretStore.getApiKey(backend.id)
            },
        )
    }
    var keySaveError by remember(backend) { mutableStateOf<String?>(null) }

    // Custom LLM draft state
    fun loadCustomDraft(): CustomLlmDraft = CustomLlmDraft(
        url = summaryPrefs.customLlmUrl,
        format = summaryPrefs.customLlmFormat,
        apiKey = secretStore.getApiKey(SummaryBackend.CUSTOM_LLM.id),
        headers = secretStore.getCustomLlmHeaders(),
        model = summaryPrefs.getModel(SummaryBackend.CUSTOM_LLM),
    )

    var customSaved by remember { mutableStateOf(loadCustomDraft()) }
    var customDraft by remember { mutableStateOf(customSaved) }
    var customSavedBanner by remember { mutableStateOf(false) }
    var customSaveError by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            signInJob?.cancel()
            signInJob = null
        }
    }

    fun startDeviceCodeSignIn() {
        signInJob?.cancel()
        activeDeviceCode = null
        signInError = null
        showDeviceDialog = true
        signInJob = scope.launch {
            try {
                val error = authManager.signInWithDeviceCode { code ->
                    activeDeviceCode = code
                }
                if (error == null) {
                    isSignedIn = true
                    signInError = null
                    showDeviceDialog = false
                } else {
                    signInError = error
                    showDeviceDialog = false
                }
            } catch (_: CancellationException) {
                showDeviceDialog = false
            } finally {
                activeDeviceCode = null
                signInJob = null
            }
        }
    }

    fun cancelDeviceCodeSignIn() {
        signInJob?.cancel()
        signInJob = null
        activeDeviceCode = null
        showDeviceDialog = false
    }

    Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16)) {
        if (showMasterToggle) {
            SummaryCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text("Meeting Summaries", style = MuesliTypography.headline, color = colors.textPrimary)
                        Text(
                            "Structured notes after local transcription. Transcript text is sent only when enabled.",
                            style = MuesliTypography.caption,
                            color = colors.textSecondary,
                        )
                    }
                    Switch(
                        checked = summariesEnabled,
                        onCheckedChange = {
                            summariesEnabled = it
                            store.summariesEnabled = it
                            if (!it) {
                                cancelDeviceCodeSignIn()
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = colors.onAccent,
                            checkedTrackColor = colors.accent,
                            uncheckedThumbColor = colors.textSecondary,
                            uncheckedTrackColor = colors.surfacePrimary,
                            uncheckedBorderColor = colors.surfaceBorder,
                        ),
                    )
                }
            }
        }

        AnimatedVisibility(visible = !showMasterToggle || summariesEnabled) {
            Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16)) {
                // Backend picker
                SummaryCard {
                    Text("Summary Provider", style = MuesliTypography.headline, color = colors.textPrimary)
                    SummaryBackend.entries.forEachIndexed { index, option ->
                        SummaryChoiceRow(
                            title = option.label,
                            subtitle = option.subtitle,
                            selected = backend == option,
                            onClick = {
                                backend = option
                                summaryPrefs.backend = option
                                selectedModel = summaryPrefs.getModel(option)
                                if (option == SummaryBackend.CUSTOM_LLM) {
                                    val stored = loadCustomDraft()
                                    customSaved = stored
                                    customDraft = stored
                                    customSavedBanner = false
                                    customSaveError = null
                                }
                            },
                        )
                        if (index < SummaryBackend.entries.lastIndex) {
                            HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
                        }
                    }
                }

                when (backend) {
                    SummaryBackend.CHATGPT -> {
                        SummaryCard {
                            Text("ChatGPT Account", style = MuesliTypography.headline, color = colors.textPrimary)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(if (isSignedIn) colors.success else colors.textTertiary),
                                )
                                Spacer(modifier = Modifier.width(MuesliSpacing.s8))
                                Text(
                                    if (isSignedIn) "Signed in" else "Not signed in",
                                    style = MuesliTypography.callout,
                                    color = if (isSignedIn) colors.success else colors.textSecondary,
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            if (!isSignedIn) {
                                MuesliPrimaryButton(
                                    onClick = ::startDeviceCodeSignIn,
                                    enabled = signInJob == null,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Sign in with ChatGPT", color = colors.onAccent)
                                }
                                Text(
                                    "Uses a one-time code at auth.openai.com/codex/device. Credentials are encrypted on this device.",
                                    style = MuesliTypography.caption,
                                    color = colors.textSecondary,
                                )
                            } else {
                                TextButton(
                                    onClick = {
                                        authManager.signOut()
                                        isSignedIn = false
                                        signInError = null
                                    },
                                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                                ) {
                                    Text("Sign Out", style = MuesliTypography.captionMedium, color = colors.destructive)
                                }
                            }

                            signInError?.let {
                                Text(it, style = MuesliTypography.caption, color = colors.destructive)
                            }
                        }

                        SummaryModelCard(
                            presets = SummaryModelPreset.menuPresets(backend.presets, selectedModel),
                            selectedModel = selectedModel,
                            defaultModelId = backend.defaultModel,
                            onSelect = { modelId ->
                                selectedModel = modelId
                                summaryPrefs.setModel(backend, modelId)
                            },
                        )
                    }

                    SummaryBackend.OPENROUTER,
                    SummaryBackend.OPENAI,
                    SummaryBackend.ANTHROPIC,
                    -> {
                        SummaryCard {
                            SummaryFieldTitle(icon = Icons.Default.Key, title = "${backend.label} API Key")
                            OutlinedTextField(
                                value = apiKeyInput,
                                onValueChange = { value ->
                                    apiKeyInput = value
                                    try {
                                        secretStore.putApiKey(backend.id, value)
                                        keySaveError = null
                                    } catch (e: Exception) {
                                        keySaveError = e.message ?: "Failed to save API key."
                                    }
                                },
                                placeholder = { Text(apiKeyPlaceholder(backend), color = colors.textTertiary) },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                textStyle = MuesliTypography.body,
                                colors = summaryTextFieldColors(),
                                shape = RoundedCornerShape(MuesliCorners.small),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                if (apiKeyInput.isNotBlank()) {
                                    "Key encrypted in Android Keystore on this device."
                                } else {
                                    apiKeyHint(backend)
                                },
                                style = MuesliTypography.caption,
                                color = if (apiKeyInput.isNotBlank()) colors.success else colors.textSecondary,
                            )
                            keySaveError?.let {
                                Text(it, style = MuesliTypography.caption, color = colors.destructive)
                            }
                        }

                        SummaryModelCard(
                            presets = SummaryModelPreset.menuPresets(backend.presets, selectedModel),
                            selectedModel = selectedModel,
                            defaultModelId = backend.defaultModel,
                            onSelect = { modelId ->
                                selectedModel = modelId
                                summaryPrefs.setModel(backend, modelId)
                            },
                        )
                    }

                    SummaryBackend.CUSTOM_LLM -> {
                        CustomLlmEditorCard(
                            draft = customDraft,
                            saved = customSaved,
                            showsSavedConfirmation = customSavedBanner,
                            saveError = customSaveError,
                            onDraftChange = { updated ->
                                customDraft = updated
                                if (updated.hasChanges(customSaved)) {
                                    customSavedBanner = false
                                }
                            },
                            onSave = {
                                try {
                                    customDraft.save(
                                        loadApiKey = { secretStore.getApiKey(SummaryBackend.CUSTOM_LLM.id) },
                                        saveApiKey = { key -> secretStore.putApiKey(SummaryBackend.CUSTOM_LLM.id, key) },
                                        loadHeaders = { secretStore.getCustomLlmHeaders() },
                                        saveHeaders = { headers -> secretStore.putCustomLlmHeaders(headers) },
                                        savePrefs = { url, format, model -> summaryPrefs.saveCustomLlmPrefs(url, format, model) },
                                    )
                                    val reloaded = loadCustomDraft()
                                    customSaved = reloaded
                                    customDraft = reloaded
                                    customSaveError = null
                                    customSavedBanner = true
                                } catch (e: Exception) {
                                    customSaveError = e.message ?: "Failed to save Custom LLM settings."
                                }
                            },
                        )
                    }
                }

                Text(
                    if (backend == SummaryBackend.CUSTOM_LLM) {
                        "Transcripts are sent only to this endpoint, such as your own server on Tailscale."
                    } else {
                        "Transcripts are sent to ${backend.label} for summaries. API usage is billed separately."
                    },
                    style = MuesliTypography.caption,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(horizontal = MuesliSpacing.s4),
                )
            }
        }
    }

    if (showDeviceDialog) {
        ChatGptDeviceCodeDialog(
            deviceCode = activeDeviceCode,
            onCopyCode = { code ->
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("ChatGPT Sign-In Code", code))
            },
            onOpenVerificationUrl = { url ->
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                }
            },
            onCancel = ::cancelDeviceCodeSignIn,
        )
    }
}

@Composable
private fun SummaryModelCard(
    presets: List<SummaryModelPreset>,
    selectedModel: String,
    defaultModelId: String,
    onSelect: (String) -> Unit,
) {
    val colors = MuesliTheme.colors
    SummaryCard {
        SummaryFieldTitle(icon = Icons.Default.Memory, title = "Summary Model")
        presets.forEachIndexed { index, preset ->
            val subtitle = buildString {
                append(preset.id)
                if (preset.id == defaultModelId) append(" · default")
            }
            SummaryChoiceRow(
                title = preset.label,
                subtitle = subtitle,
                selected = selectedModel == preset.id,
                onClick = { onSelect(preset.id) },
            )
            if (index < presets.lastIndex) {
                HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
            }
        }
    }
}

@Composable
private fun CustomLlmEditorCard(
    draft: CustomLlmDraft,
    saved: CustomLlmDraft,
    showsSavedConfirmation: Boolean,
    saveError: String?,
    onDraftChange: (CustomLlmDraft) -> Unit,
    onSave: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val hasChanges = draft.hasChanges(saved)
    val blocker = draft.saveBlocker
    val canSave = hasChanges && blocker == null

    SummaryCard {
        // Format selector (segmented pills)
        Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8)) {
            Text("API Format", style = MuesliTypography.headline, color = colors.textPrimary)
            Row(
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                modifier = Modifier.fillMaxWidth(),
            ) {
                CustomLlmFormat.entries.forEach { format ->
                    val selected = draft.format == format
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .muesliPressable(scale = 0.97f)
                            .clip(RoundedCornerShape(MuesliCorners.small))
                            .background(if (selected) colors.accent else colors.surfacePrimary)
                            .border(
                                width = 0.5.dp,
                                color = if (selected) colors.accent else colors.surfaceBorder,
                                shape = RoundedCornerShape(MuesliCorners.small),
                            )
                            .clickable { onDraftChange(draft.copy(format = format)) }
                            .padding(vertical = 10.dp, horizontal = MuesliSpacing.s8),
                    ) {
                        Text(
                            format.label,
                            style = MuesliTypography.captionMedium,
                            color = if (selected) colors.onAccent else colors.textPrimary,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // Endpoint
        Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4)) {
            SummaryFieldTitle(icon = Icons.Default.Link, title = "Endpoint")
            OutlinedTextField(
                value = draft.url,
                onValueChange = { onDraftChange(draft.copy(url = it)) },
                placeholder = { Text(draft.format.endpointPlaceholder, color = colors.textTertiary) },
                singleLine = true,
                textStyle = MuesliTypography.body,
                colors = summaryTextFieldColors(),
                shape = RoundedCornerShape(MuesliCorners.small),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                CustomLlmEndpoint.ENDPOINT_HELP,
                style = MuesliTypography.caption,
                color = colors.textSecondary,
            )
        }

        // API key
        Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4)) {
            SummaryFieldTitle(icon = Icons.Default.Key, title = "API Key")
            OutlinedTextField(
                value = draft.apiKey,
                onValueChange = { onDraftChange(draft.copy(apiKey = it)) },
                placeholder = { Text(draft.format.apiKeyPlaceholder, color = colors.textTertiary) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                textStyle = MuesliTypography.body,
                colors = summaryTextFieldColors(),
                shape = RoundedCornerShape(MuesliCorners.small),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // Headers editor (up to 20)
        Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8)) {
            Text("Headers", style = MuesliTypography.headline, color = colors.textPrimary)
            Text(
                "Optional authentication or routing headers. Encrypted in Android Keystore.",
                style = MuesliTypography.caption,
                color = colors.textSecondary,
            )
            draft.headers.forEachIndexed { idx, header ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedTextField(
                        value = header.name,
                        onValueChange = { name ->
                            val updated = draft.headers.toMutableList()
                            updated[idx] = header.copy(name = name)
                            onDraftChange(draft.copy(headers = updated))
                        },
                        placeholder = { Text("Name", color = colors.textTertiary) },
                        singleLine = true,
                        textStyle = MuesliTypography.callout,
                        colors = summaryTextFieldColors(),
                        shape = RoundedCornerShape(MuesliCorners.small),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = header.value,
                        onValueChange = { value ->
                            val updated = draft.headers.toMutableList()
                            updated[idx] = header.copy(value = value)
                            onDraftChange(draft.copy(headers = updated))
                        },
                        placeholder = { Text("Value", color = colors.textTertiary) },
                        singleLine = true,
                        textStyle = MuesliTypography.callout,
                        colors = summaryTextFieldColors(),
                        shape = RoundedCornerShape(MuesliCorners.small),
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            onDraftChange(draft.copy(headers = draft.headers.filterNot { it.id == header.id }))
                        },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = "Remove header",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            TextButton(
                onClick = {
                    onDraftChange(draft.copy(headers = draft.headers + CustomLlmRequestHeader()))
                },
                enabled = draft.headers.count() < CustomLlmHeaders.MAX_COUNT,
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(MuesliSpacing.s4))
                Text(
                    "Add Header (${draft.headers.size}/${CustomLlmHeaders.MAX_COUNT})",
                    style = MuesliTypography.captionMedium,
                )
            }
        }

        // Model
        Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4)) {
            SummaryFieldTitle(icon = Icons.Default.Memory, title = "Model")
            OutlinedTextField(
                value = draft.model,
                onValueChange = { onDraftChange(draft.copy(model = it)) },
                placeholder = { Text(draft.format.modelPlaceholder, color = colors.textTertiary) },
                singleLine = true,
                textStyle = MuesliTypography.body,
                colors = summaryTextFieldColors(),
                shape = RoundedCornerShape(MuesliCorners.small),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // Save button & status
        MuesliPrimaryButton(
            onClick = onSave,
            enabled = canSave,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                Icons.Default.Check,
                contentDescription = null,
                tint = if (canSave) colors.onAccent else colors.textSecondary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(MuesliSpacing.s8))
            Text(
                "Save",
                color = if (canSave) colors.onAccent else colors.textSecondary,
            )
        }

        val statusRow: Triple<androidx.compose.ui.graphics.vector.ImageVector, String, androidx.compose.ui.graphics.Color>? = when {
            showsSavedConfirmation && !hasChanges -> Triple(Icons.Default.CheckCircle, "Saved", colors.success)
            hasChanges && blocker != null -> Triple(Icons.Default.ErrorOutline, blocker, colors.textSecondary)
            hasChanges -> Triple(Icons.Default.ErrorOutline, "Unsaved changes", colors.textSecondary)
            else -> null
        }
        statusRow?.let { (icon, text, tint) ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
            ) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
                Text(text, style = MuesliTypography.caption, color = tint)
            }
        }

        saveError?.let {
            Text(it, style = MuesliTypography.caption, color = colors.destructive)
        }
    }
}

@Composable
private fun ChatGptDeviceCodeDialog(
    deviceCode: ChatGptDeviceCode?,
    onCopyCode: (String) -> Unit,
    onOpenVerificationUrl: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val colors = MuesliTheme.colors
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000L)
            copied = false
        }
    }

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(dismissOnClickOutside = false),
    ) {
        MuesliSurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(MuesliSpacing.s20),
            ) {
                Text(
                    "Sign in with ChatGPT",
                    style = MuesliTypography.title3,
                    color = colors.textPrimary,
                    textAlign = TextAlign.Center,
                )

                if (deviceCode == null) {
                    CircularProgressIndicator(
                        color = colors.accent,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(28.dp),
                    )
                    Text(
                        "Requesting sign-in code…",
                        style = MuesliTypography.callout,
                        color = colors.textSecondary,
                    )
                } else {
                    Text(
                        "Enter this one-time code at auth.openai.com/codex/device to authorize Muesli.",
                        style = MuesliTypography.callout,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center,
                    )

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(MuesliCorners.medium))
                            .background(colors.surfacePrimary)
                            .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(MuesliCorners.medium))
                            .padding(vertical = MuesliSpacing.s16, horizontal = MuesliSpacing.s12),
                    ) {
                        Text(
                            text = deviceCode.userCode,
                            style = MuesliTypography.title1.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 3.sp,
                            ),
                            color = colors.textPrimary,
                            textAlign = TextAlign.Center,
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        OutlinedButton(
                            onClick = {
                                onCopyCode(deviceCode.userCode)
                                copied = true
                            },
                            shape = RoundedCornerShape(MuesliCorners.medium),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textPrimary),
                            modifier = Modifier.weight(1f).height(44.dp),
                        ) {
                            Icon(
                                if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                                contentDescription = null,
                                tint = if (copied) colors.success else colors.textPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (copied) "Copied" else "Copy Code",
                                style = MuesliTypography.captionMedium,
                                color = if (copied) colors.success else colors.textPrimary,
                            )
                        }

                        MuesliPrimaryButton(
                            onClick = { onOpenVerificationUrl(deviceCode.verificationUrl) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier.weight(1f).height(44.dp),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                tint = colors.onAccent,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                "Open Site",
                                style = MuesliTypography.captionMedium,
                                color = colors.onAccent,
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                    ) {
                        CircularProgressIndicator(
                            color = colors.accent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            "Waiting for approval… Return to Muesli after signing in.",
                            style = MuesliTypography.caption,
                            color = colors.textSecondary,
                        )
                    }
                }

                TextButton(onClick = onCancel) {
                    Text("Cancel", style = MuesliTypography.callout, color = colors.textSecondary)
                }
            }
        }
    }
}

// ── small local UI helpers ───────────────────────────────────────────────

@Composable
private fun SummaryCard(content: @Composable ColumnScope.() -> Unit) {
    MuesliSurfaceCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MuesliSpacing.s16),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
            content = content,
        )
    }
}

@Composable
private fun SummaryFieldTitle(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
) {
    val colors = MuesliTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
    ) {
        Icon(icon, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
        Text(title, style = MuesliTypography.headline, color = colors.textPrimary)
    }
}

@Composable
private fun SummaryChoiceRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MuesliTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .muesliPressable(scale = 0.985f)
            .clip(RoundedCornerShape(MuesliCorners.small))
            .clickable(onClick = onClick)
            .padding(vertical = MuesliSpacing.s8, horizontal = MuesliSpacing.s4),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                title,
                style = if (selected) MuesliTypography.headline else MuesliTypography.callout,
                color = if (selected) colors.accent else colors.textPrimary,
            )
            Text(subtitle, style = MuesliTypography.caption, color = colors.textSecondary)
        }
        if (selected) {
            Icon(
                Icons.Default.Check,
                contentDescription = "Selected",
                tint = colors.accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun summaryTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = MuesliTheme.colors.surfacePrimary,
    unfocusedContainerColor = MuesliTheme.colors.surfacePrimary,
    focusedTextColor = MuesliTheme.colors.textPrimary,
    unfocusedTextColor = MuesliTheme.colors.textPrimary,
    cursorColor = MuesliTheme.colors.accent,
    focusedBorderColor = MuesliTheme.colors.accent,
    unfocusedBorderColor = MuesliTheme.colors.surfaceBorder,
)

private fun apiKeyPlaceholder(backend: SummaryBackend): String = when (backend) {
    SummaryBackend.OPENROUTER -> "sk-or-..."
    SummaryBackend.OPENAI -> "sk-..."
    SummaryBackend.ANTHROPIC -> "sk-ant-..."
    else -> "API key"
}

private fun apiKeyHint(backend: SummaryBackend): String = when (backend) {
    SummaryBackend.OPENROUTER -> "Get a key at openrouter.ai/keys"
    SummaryBackend.OPENAI -> "Get a key at platform.openai.com/api-keys"
    SummaryBackend.ANTHROPIC -> "Get a key at console.anthropic.com"
    else -> ""
}
