package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.domain.model.AiProvider
import com.example.domain.model.VideoItem
import com.example.domain.repository.AiProviderConfigRepository
import com.example.utils.Formatters
import com.google.firebase.Firebase
import com.google.firebase.ai.Chat
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.content
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout

data class GeminiVideoContext(
  val video: VideoItem,
  val positionMs: Long,
  val durationMs: Long,
  val videoWidth: Int,
  val videoHeight: Int,
  val codecMime: String?,
  val codecFourCc: String?,
  val activeSubtitles: String?,
  val capturedFrame: Bitmap? = null,
  val capturedFrames: List<SampledVideoFrame> = emptyList(),
) {
  fun allFrames(): List<SampledVideoFrame> =
    if (capturedFrames.isNotEmpty()) {
      capturedFrames
    } else {
      capturedFrame?.let { listOf(SampledVideoFrame(positionMs, it)) } ?: emptyList()
    }
}

sealed interface GeminiStreamEvent {
  data class Streaming(val accumulatedText: String) : GeminiStreamEvent

  data class Completed(val finalText: String) : GeminiStreamEvent

  data class Error(val message: String) : GeminiStreamEvent
}

interface VideoAiAssistant {
  fun resetSession()

  fun askQuestionStream(
    question: String,
    videoContext: GeminiVideoContext?,
  ): Flow<GeminiStreamEvent>
}

@Singleton
class GeminiVideoAssistant
@Inject
constructor(
  private val aiProviderConfigRepository: AiProviderConfigRepository,
  private val externalAiProviderClient: ExternalAiProviderClient,
) : VideoAiAssistant {

  companion object {
    private const val TAG = "GeminiVideoAssistant"
    private const val TIMEOUT_MS = 60_000L
  }

  private val firebaseModels = mutableMapOf<String, GenerativeModel>()

  private fun getOrCreateFirebaseModel(modelName: String): GenerativeModel =
    synchronized(firebaseModels) {
      firebaseModels.getOrPut(modelName) {
        Firebase.ai.generativeModel(
          modelName = modelName,
          systemInstruction = content { text(AiPromptBuilder.SYSTEM_INSTRUCTION) },
        )
      }
    }

  private var activeChat: Chat? = null
  private var activeVideoId: String? = null
  private var activeSessionSignature: String? = null
  private val externalHistory = mutableListOf<AiChatTurn>()

  override fun resetSession() {
    activeChat = null
    activeVideoId = null
    activeSessionSignature = null
    externalHistory.clear()
  }

  override fun askQuestionStream(
    question: String,
    videoContext: GeminiVideoContext?,
  ): Flow<GeminiStreamEvent> = flow {
    val cleanQuestion = question.trim()
    if (cleanQuestion.isEmpty()) {
      emit(GeminiStreamEvent.Error("Please enter a question."))
      return@flow
    }

    val configState = aiProviderConfigRepository.state.first()
    val provider = configState.activeProvider
    val entry = configState.activeEntry()
    val selectedModel = entry.effectiveModelName()
    val useFirebaseGemini = provider == AiProvider.GEMINI && !entry.hasApiKey

    val targetVideoId = videoContext?.video?.id
    val newSignature =
      if (useFirebaseGemini) {
        "firebase_gemini|$selectedModel"
      } else {
        "${provider.id}|$selectedModel|${entry.effectiveBaseUrl()}|${entry.apiKey.hashCode()}"
      }

    if (
      (targetVideoId != null && targetVideoId != activeVideoId) ||
        (activeSessionSignature != null && activeSessionSignature != newSignature)
    ) {
      activeChat = null
      externalHistory.clear()
    }
    if (targetVideoId != null) {
      activeVideoId = targetVideoId
    }
    activeSessionSignature = newSignature

    val promptText = AiPromptBuilder.buildContextPromptText(cleanQuestion, videoContext)

    if (useFirebaseGemini) {
      streamViaFirebaseGemini(selectedModel, promptText, videoContext).collect { emit(it) }
    } else {
      val frameBase64List =
        if (provider.supportsVision) {
          AiPromptBuilder.encodeFramesJpegBase64(videoContext?.allFrames().orEmpty())
        } else {
          emptyList()
        }
      streamViaExternalProvider(
        providerLabel = provider.displayName,
        promptText = promptText,
        userTurnSummary = cleanQuestion,
      ) {
        externalAiProviderClient.streamResponse(
          entry = entry,
          promptText = promptText,
          history = externalHistory.toList(),
          imageBase64List = frameBase64List,
        )
      }
        .collect { emit(it) }
    }
  }

  private fun streamViaFirebaseGemini(
    modelName: String,
    promptText: String,
    videoContext: GeminiVideoContext?,
  ): Flow<GeminiStreamEvent> = flow {
    val model = getOrCreateFirebaseModel(modelName)
    val chat = activeChat ?: model.startChat().also { activeChat = it }
    val frames = videoContext?.allFrames().orEmpty()
    val promptContent = buildFirebaseContent(promptText, frames)
    val accumulated = StringBuilder()

    try {
      withTimeout(TIMEOUT_MS) {
        chat.sendMessageStream(promptContent).collect { chunk ->
          val chunkText = chunk.text.orEmpty()
          if (chunkText.isNotEmpty()) {
            accumulated.append(chunkText)
            emit(GeminiStreamEvent.Streaming(accumulated.toString()))
          }
        }
      }
      val finalText = accumulated.toString().trim()
      if (finalText.isNotEmpty()) {
        emit(GeminiStreamEvent.Completed(finalText))
      } else {
        activeChat = null
        emit(GeminiStreamEvent.Error("Gemini returned an empty response. Please try asking again."))
      }
    } catch (e: TimeoutCancellationException) {
      activeChat = null
      Log.e(TAG, "Gemini request timed out after ${TIMEOUT_MS}ms", e)
      emit(
        GeminiStreamEvent.Error(
          "Gemini timed out after 60 seconds. Check your connection and retry."
        )
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      activeChat = null
      Log.e(TAG, "Firebase AI Gemini request failed", e)
      emit(GeminiStreamEvent.Error(AiErrorMapper.mapFirebaseAiThrowable(e)))
    }
  }

  private fun streamViaExternalProvider(
    providerLabel: String,
    promptText: String,
    userTurnSummary: String,
    callStream: () -> Flow<GeminiStreamEvent>,
  ): Flow<GeminiStreamEvent> = flow {
    try {
      var completedReply: String? = null
      withTimeout(TIMEOUT_MS) {
        callStream().collect { event ->
          if (event is GeminiStreamEvent.Completed) {
            completedReply = event.finalText
          }
          emit(event)
        }
      }
      val reply = completedReply?.trim()
      if (!reply.isNullOrEmpty()) {
        externalHistory.add(AiChatTurn("user", promptText.ifBlank { userTurnSummary }))
        externalHistory.add(AiChatTurn("assistant", reply))
      }
    } catch (e: TimeoutCancellationException) {
      Log.e(TAG, "$providerLabel request timed out after ${TIMEOUT_MS}ms", e)
      emit(
        GeminiStreamEvent.Error(
          "$providerLabel timed out after 60 seconds. Check your network or server URL."
        )
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.e(TAG, "$providerLabel request failed", e)
      emit(
        GeminiStreamEvent.Error(
          e.localizedMessage?.takeIf { it.isNotBlank() }
            ?: "Unable to reach $providerLabel. Check your API key, endpoint URL, and internet."
        )
      )
    }
  }

  private fun buildFirebaseContent(
    promptText: String,
    frames: List<SampledVideoFrame>,
  ): Content =
    content("user") {
      frames.forEach { frame ->
        image(frame.bitmap)
        text("[Video frame @ ${Formatters.formatDuration(frame.timestampMs)}]")
      }
      text(promptText)
    }
}
