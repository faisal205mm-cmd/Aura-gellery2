package com.example.ui.home

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.domain.model.AiProvider
import com.example.utils.Formatters

private val QUICK_PROMPTS =
  listOf(
    "Full summary of this video",
    "Explain video in full details",
    "এই ভিডিওর পুরো সারমর্ম ও বিস্তারিত বলো",
    "What is shown right now?",
  )

@Composable
fun GeminiMiniChatPanel(
  messages: List<GeminiChatMessage>,
  isStreaming: Boolean,
  errorMessage: String?,
  currentPositionMs: Long,
  hasVideoContext: Boolean,
  activeProvider: AiProvider = AiProvider.GEMINI,
  activeProviderLabel: String = "Gemini (Built-in AI)",
  configuredProviders: List<AiProvider> = listOf(AiProvider.GEMINI),
  canRetry: Boolean = false,
  onSelectProvider: (AiProvider) -> Unit = {},
  onUseBuiltInGemini: () -> Unit = {},
  onRetryLastQuestion: () -> Unit = {},
  onDismissError: () -> Unit = {},
  onOpenApiSettings: () -> Unit = {},
  onSendQuestion: (String) -> Unit,
  onClearChat: () -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  var inputText by rememberSaveable { mutableStateOf("") }
  val messageScrollState = rememberScrollState()

  LaunchedEffect(messages.size, messages.lastOrNull()?.text?.length, isStreaming) {
    if (messages.isNotEmpty()) {
      messageScrollState.animateScrollTo(messageScrollState.maxValue)
    }
  }

  val submitCurrent = {
    val trimmed = inputText.trim()
    if (trimmed.isNotEmpty() && !isStreaming) {
      inputText = ""
      onSendQuestion(trimmed)
    }
  }

  Surface(
    modifier = modifier.fillMaxWidth().testTag("gemini_mini_chat_panel"),
    shape = RoundedCornerShape(20.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    tonalElevation = 2.dp,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Surface(
          shape = CircleShape,
          color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
          modifier = Modifier.size(30.dp),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = Icons.Rounded.AutoAwesome,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(18.dp),
            )
          }
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = activeProviderLabel,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.testTag("gemini_active_provider_label"),
          )
          Text(
            text =
              if (hasVideoContext && currentPositionMs > 0L) {
                "Video context • @ ${Formatters.formatDuration(currentPositionMs)}"
              } else if (hasVideoContext) {
                "Ask about this video or anything else"
              } else {
                "Ask AI anything"
              },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }

        if (messages.isNotEmpty()) {
          IconButton(
            onClick = onClearChat,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("gemini_clear_chat_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.DeleteOutline,
              contentDescription = "Clear Gemini chat",
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
        IconButton(
          onClick = onClose,
          modifier = Modifier.minimumInteractiveComponentSize().testTag("gemini_close_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = "Close Gemini chat",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

      if (configuredProviders.size > 1) {
        Row(
          modifier =
            Modifier.fillMaxWidth()
              .horizontalScroll(rememberScrollState())
              .padding(horizontal = 12.dp, vertical = 6.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          configuredProviders.forEach { provider ->
            val isSelected = provider == activeProvider
            AssistChip(
              onClick = { onSelectProvider(provider) },
              enabled = !isStreaming,
              label = { Text(provider.displayName, style = MaterialTheme.typography.labelSmall) },
              colors =
                AssistChipDefaults.assistChipColors(
                  containerColor =
                    if (isSelected) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                  labelColor =
                    if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                ),
              modifier = Modifier.heightIn(min = 36.dp).testTag("mini_chat_provider_${provider.id}"),
            )
          }
        }
      }

      if (messages.isEmpty()) {
        Row(
          modifier =
            Modifier.fillMaxWidth()
              .horizontalScroll(rememberScrollState())
              .padding(horizontal = 12.dp, vertical = 10.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          QUICK_PROMPTS.forEachIndexed { idx, prompt ->
            AssistChip(
              onClick = { onSendQuestion(prompt) },
              enabled = !isStreaming,
              label = { Text(prompt, style = MaterialTheme.typography.labelMedium) },
              colors =
                AssistChipDefaults.assistChipColors(
                  containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                ),
              modifier = Modifier.heightIn(min = 40.dp).testTag("gemini_quick_prompt_$idx"),
            )
          }
        }
      } else {
        // Non-weighted bounded scrollable Column so messages never collapse inside HomeScreen's verticalScroll
        Column(
          verticalArrangement = Arrangement.spacedBy(8.dp),
          modifier =
            Modifier.fillMaxWidth()
              .heightIn(min = 64.dp, max = 380.dp)
              .verticalScroll(messageScrollState)
              .padding(horizontal = 12.dp, vertical = 10.dp)
              .testTag("gemini_messages_list"),
        ) {
          messages.forEach { msg ->
            GeminiMessageBubble(
              message = msg,
              assistantLabel = activeProvider.displayName,
              onCopy = { copyTextToClipboard(context, msg.text) },
            )
          }
        }
      }

      if (!errorMessage.isNullOrBlank()) {
        Surface(
          modifier =
            Modifier.fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 4.dp)
              .testTag("gemini_error_banner"),
          shape = RoundedCornerShape(12.dp),
          color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.88f),
        ) {
          Column(modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 4.dp, end = 4.dp)) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f),
              )
              IconButton(
                onClick = onDismissError,
                modifier = Modifier.minimumInteractiveComponentSize().testTag("gemini_error_dismiss_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Close,
                  contentDescription = "Dismiss error",
                  tint = MaterialTheme.colorScheme.onErrorContainer,
                  modifier = Modifier.size(16.dp),
                )
              }
            }
            Row(
              modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
              horizontalArrangement = Arrangement.End,
            ) {
              if (activeProvider != AiProvider.GEMINI) {
                TextButton(
                  onClick = onUseBuiltInGemini,
                  modifier =
                    Modifier.heightIn(min = 40.dp).testTag("gemini_error_switch_gemini_button"),
                ) {
                  Text("Use Gemini", color = MaterialTheme.colorScheme.onErrorContainer)
                }
              }
              TextButton(
                onClick = onOpenApiSettings,
                modifier = Modifier.heightIn(min = 40.dp).testTag("gemini_error_settings_button"),
              ) {
                Text("API Keys", color = MaterialTheme.colorScheme.onErrorContainer)
              }
              if (canRetry) {
                TextButton(
                  onClick = onRetryLastQuestion,
                  modifier = Modifier.heightIn(min = 40.dp).testTag("gemini_error_retry_button"),
                ) {
                  Text("Retry", color = MaterialTheme.colorScheme.onErrorContainer)
                }
              }
            }
          }
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        OutlinedTextField(
          value = inputText,
          onValueChange = { inputText = it },
          placeholder = {
            Text(
              text = "Ask about this video or anything...",
              style = MaterialTheme.typography.bodyMedium,
            )
          },
          singleLine = false,
          maxLines = 3,
          shape = RoundedCornerShape(24.dp),
          colors =
            OutlinedTextFieldDefaults.colors(
              focusedContainerColor = MaterialTheme.colorScheme.surface,
              unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            ),
          keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
          keyboardActions = KeyboardActions(onSend = { submitCurrent() }),
          modifier = Modifier.weight(1f).testTag("gemini_chat_input"),
        )

        FilledIconButton(
          onClick = submitCurrent,
          enabled = inputText.isNotBlank() && !isStreaming,
          colors =
            IconButtonDefaults.filledIconButtonColors(
              containerColor = MaterialTheme.colorScheme.primary,
              contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
          modifier = Modifier.size(48.dp).testTag("gemini_chat_send_button"),
        ) {
          if (isStreaming) {
            CircularProgressIndicator(
              modifier = Modifier.size(18.dp),
              strokeWidth = 2.dp,
              color = MaterialTheme.colorScheme.onPrimary,
            )
          } else {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.Send,
              contentDescription = "Send question to Gemini",
            )
          }
        }
      }
    }
  }
}

@Composable
private fun GeminiMessageBubble(
  message: GeminiChatMessage,
  assistantLabel: String,
  onCopy: () -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = if (message.isUser) Arrangement.End else Arrangement.Start,
  ) {
    Surface(
      shape = RoundedCornerShape(16.dp),
      color =
        if (message.isUser) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceContainerHigh,
      modifier = Modifier.widthIn(max = 520.dp),
    ) {
      Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
        if (message.isUser) {
          Text(
            text = message.text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
          )
        } else {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.AutoAwesome,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(14.dp),
            )
            Text(
              text = assistantLabel,
              style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
              color = MaterialTheme.colorScheme.primary,
              modifier = Modifier.weight(1f),
            )
            if (!message.isStreaming && message.text.isNotBlank()) {
              IconButton(
                onClick = onCopy,
                modifier = Modifier.size(28.dp),
              ) {
                Icon(
                  imageVector = Icons.Rounded.ContentCopy,
                  contentDescription = "Copy Gemini response",
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.size(14.dp),
                )
              }
            }
          }
          Spacer(modifier = Modifier.padding(top = 4.dp))
          if (message.text.isBlank() && message.isStreaming) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
              Text(
                text = "Analyzing video & generating answer…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          } else {
            SelectionContainer {
              Text(
                text = message.text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
              )
            }
          }
        }
      }
    }
  }
}

private fun copyTextToClipboard(context: Context, text: String) {
  if (text.isBlank()) return
  val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
  clipboard.setPrimaryClip(ClipData.newPlainText("Gemini Response", text))
  Toast.makeText(context, "Copied response", Toast.LENGTH_SHORT).show()
}
