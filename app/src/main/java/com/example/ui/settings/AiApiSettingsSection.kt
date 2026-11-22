package com.example.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.model.AiProvider
import com.example.domain.model.AiProviderSettingsState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiApiSettingsSection(
  aiState: AiProviderSettingsState,
  feedbackMessage: String?,
  feedbackIsError: Boolean,
  ollamaModels: List<String>,
  isFetchingOllamaModels: Boolean,
  isTestingConnection: Boolean = false,
  onSelectActiveProvider: (AiProvider) -> Unit,
  onSaveProviderConfig: (AiProvider, String, String, String) -> Unit,
  onClearProviderKey: (AiProvider) -> Unit,
  onFetchOllamaModels: (String, String) -> Unit,
  onTestConnection: (AiProvider, String, String, String) -> Unit = { _, _, _, _ -> },
  onDismissFeedback: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  var editingProvider by rememberSaveable { mutableStateOf(aiState.activeProvider) }
  val storedEntry = aiState.entryFor(editingProvider)

  var apiKeyInput by remember(editingProvider, storedEntry.apiKey) {
    mutableStateOf(storedEntry.apiKey)
  }
  var modelInput by remember(editingProvider, storedEntry.modelName) {
    mutableStateOf(storedEntry.effectiveModelName())
  }
  var baseUrlInput by remember(editingProvider, storedEntry.baseUrl) {
    mutableStateOf(storedEntry.baseUrl)
  }
  var showApiKeyPlain by rememberSaveable { mutableStateOf(false) }

  LaunchedEffect(aiState.activeProvider) {
    if (aiState.activeProvider != editingProvider) {
      editingProvider = aiState.activeProvider
    }
  }

  Column(modifier = modifier.fillMaxWidth().widthIn(max = 640.dp)) {
    Text(
      text = "AI Providers & API Key Bar",
      style = MaterialTheme.typography.labelLarge,
      color = MaterialTheme.colorScheme.primary,
      modifier = Modifier.padding(start = 6.dp, bottom = 6.dp),
    )

    Surface(
      shape = MaterialTheme.shapes.large,
      tonalElevation = 2.dp,
      modifier = Modifier.fillMaxWidth().testTag("settings_ai_api_key_section"),
    ) {
      Column(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        // Active AI summary header
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(38.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.AutoAwesome,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onPrimaryContainer,
              modifier = Modifier.padding(8.dp),
            )
          }
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "Active Video AI: ${aiState.activeModeBadge()}",
              style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.testTag("settings_active_ai_badge"),
            )
            Text(
              text = "Used whenever you tap Ask Gemini below a playing video",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }

        // Provider switcher chips
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          AiProvider.entries.forEach { provider ->
            val providerEntry = aiState.entryFor(provider)
            val isEditing = editingProvider == provider
            val isReadyBadge = providerEntry.hasCustomSettings ||
              (provider == AiProvider.GEMINI && aiState.activeProvider == AiProvider.GEMINI)
            FilterChip(
              selected = isEditing,
              onClick = {
                editingProvider = provider
                onSelectActiveProvider(provider)
              },
              label = { Text(provider.displayName) },
              leadingIcon =
                if (isReadyBadge) {
                  {
                    Icon(
                      imageVector = Icons.Rounded.CheckCircle,
                      contentDescription = null,
                      modifier = Modifier.size(16.dp),
                    )
                  }
                } else null,
              modifier = Modifier.heightIn(min = 48.dp).testTag("ai_provider_chip_${provider.id}"),
            )
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

        // API Key Bar input
        OutlinedTextField(
          value = apiKeyInput,
          onValueChange = { apiKeyInput = it },
          label = {
            Text(
              if (editingProvider == AiProvider.OLLAMA) {
                "${editingProvider.displayName} API Key (Optional)"
              } else {
                "${editingProvider.displayName} API Key"
              }
            )
          },
          placeholder = {
            Text(
              text = editingProvider.keyHint,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          },
          supportingText = {
            Text(
              when {
                storedEntry.hasApiKey ->
                  "Saved key: ${storedEntry.maskedKeyPreview()} (encrypted on device)"
                editingProvider == AiProvider.GEMINI ->
                  "No custom key needed — built-in Gemini AI works automatically, or paste your own AIza key."
                editingProvider == AiProvider.OLLAMA ->
                  "Local Ollama runs without an API key; add one only for protected or remote endpoints."
                else -> "Paste your ${editingProvider.displayName} secret key and tap Save & Activate."
              }
            )
          },
          leadingIcon = { Icon(imageVector = Icons.Rounded.Key, contentDescription = null) },
          trailingIcon = {
            Row(verticalAlignment = Alignment.CenterVertically) {
              if (apiKeyInput.isNotEmpty()) {
                IconButton(
                  onClick = { apiKeyInput = "" },
                  modifier = Modifier.minimumInteractiveComponentSize(),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Clear,
                    contentDescription = "Clear key text",
                  )
                }
              }
              IconButton(
                onClick = { showApiKeyPlain = !showApiKeyPlain },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("ai_key_visibility_toggle"),
              ) {
                Icon(
                  imageVector =
                    if (showApiKeyPlain) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                  contentDescription = if (showApiKeyPlain) "Hide API key" else "Show API key",
                )
              }
            }
          },
          visualTransformation =
            if (showApiKeyPlain) VisualTransformation.None else PasswordVisualTransformation(),
          keyboardOptions =
            KeyboardOptions(
              keyboardType = KeyboardType.Password,
              autoCorrectEnabled = false,
            ),
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("ai_api_key_input"),
        )

        // Base URL input for Ollama, OpenAI, DeepSeek, Custom
        if (editingProvider.supportsCustomBaseUrl) {
          OutlinedTextField(
            value = baseUrlInput,
            onValueChange = { baseUrlInput = it },
            label = {
              Text(
                if (editingProvider == AiProvider.OLLAMA) "Ollama Server URL" else "API Base URL"
              )
            },
            placeholder = { Text(editingProvider.defaultBaseUrl) },
            leadingIcon = { Icon(imageVector = Icons.Rounded.Link, contentDescription = null) },
            keyboardOptions =
              KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                autoCorrectEnabled = false,
              ),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("ai_base_url_input"),
          )
        }

        // Model name input + quick presets
        OutlinedTextField(
          value = modelInput,
          onValueChange = { modelInput = it },
          label = { Text("Model Name") },
          placeholder = { Text(editingProvider.defaultModel) },
          leadingIcon = { Icon(imageVector = Icons.Rounded.SmartToy, contentDescription = null) },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("ai_model_input"),
        )

        val suggestedList =
          remember(editingProvider, ollamaModels) {
            if (editingProvider == AiProvider.OLLAMA && ollamaModels.isNotEmpty()) {
              ollamaModels.distinct()
            } else {
              editingProvider.suggestedModels
            }
          }

        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          suggestedList.forEach { preset ->
            FilterChip(
              selected = modelInput.trim() == preset,
              onClick = { modelInput = preset },
              label = { Text(preset, style = MaterialTheme.typography.labelMedium) },
              modifier = Modifier.heightIn(min = 40.dp).testTag("ai_model_chip_$preset"),
            )
          }
        }

        // Action Buttons Row
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Button(
            onClick = {
              onSaveProviderConfig(
                editingProvider,
                apiKeyInput,
                modelInput,
                baseUrlInput,
              )
            },
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("ai_save_key_button"),
          ) {
            Text(
              text =
                if (aiState.activeProvider == editingProvider && storedEntry.isConfigured) {
                  "Update & Use"
                } else {
                  "Save & Activate"
                }
            )
          }

          if (editingProvider == AiProvider.OLLAMA) {
            FilledTonalButton(
              onClick = { onFetchOllamaModels(baseUrlInput, apiKeyInput) },
              enabled = !isFetchingOllamaModels,
              modifier = Modifier.heightIn(min = 48.dp).testTag("ai_fetch_ollama_models_button"),
            ) {
              if (isFetchingOllamaModels) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
              } else {
                Icon(
                  imageVector = Icons.Rounded.Refresh,
                  contentDescription = "Fetch Ollama models",
                  modifier = Modifier.size(18.dp),
                )
              }
              Spacer(modifier = Modifier.width(6.dp))
              Text("Models")
            }
          } else {
            FilledTonalButton(
              onClick = {
                onTestConnection(editingProvider, apiKeyInput, modelInput, baseUrlInput)
              },
              enabled = !isTestingConnection,
              modifier = Modifier.heightIn(min = 48.dp).testTag("ai_test_connection_button"),
            ) {
              if (isTestingConnection) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
              } else {
                Text("Test")
              }
            }
          }

          if (storedEntry.hasApiKey) {
            OutlinedButton(
              onClick = {
                apiKeyInput = ""
                onClearProviderKey(editingProvider)
              },
              modifier = Modifier.heightIn(min = 48.dp).testTag("ai_clear_key_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = "Remove saved API key",
                modifier = Modifier.size(18.dp),
              )
            }
          }
        }

        if (!feedbackMessage.isNullOrBlank()) {
          Surface(
            shape = RoundedCornerShape(12.dp),
            color =
              if (feedbackIsError) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f)
              else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
            border =
              BorderStroke(
                width = 1.dp,
                color =
                  if (feedbackIsError) MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
                  else MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
              ),
            modifier = Modifier.fillMaxWidth().testTag("ai_settings_feedback_banner"),
          ) {
            Row(
              modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector =
                  if (feedbackIsError) Icons.Rounded.ErrorOutline else Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint =
                  if (feedbackIsError) MaterialTheme.colorScheme.onErrorContainer
                  else MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = feedbackMessage,
                style = MaterialTheme.typography.bodySmall,
                color =
                  if (feedbackIsError) MaterialTheme.colorScheme.onErrorContainer
                  else MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.weight(1f),
              )
              IconButton(
                onClick = onDismissFeedback,
                modifier = Modifier.minimumInteractiveComponentSize().testTag("ai_settings_feedback_dismiss"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Close,
                  contentDescription = "Dismiss feedback",
                  tint =
                    if (feedbackIsError) MaterialTheme.colorScheme.onErrorContainer
                    else MaterialTheme.colorScheme.onPrimaryContainer,
                  modifier = Modifier.size(18.dp),
                )
              }
            }
          }
        }
      }
    }
  }
}
