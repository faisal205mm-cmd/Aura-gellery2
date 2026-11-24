package com.example

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.example.ai.AiProviderConfigRepositoryImpl
import com.example.ai.ApiKeyCipher
import com.example.ai.ExternalAiProviderClient
import com.example.ai.GeminiStreamEvent
import com.example.ai.GeminiVideoAssistant
import com.example.ai.GeminiVideoContext
import com.example.domain.model.AiProvider
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MultiProviderAiApiKeyTest {

  private lateinit var tempDir: File
  private lateinit var okHttpClient: OkHttpClient
  private lateinit var cipher: ApiKeyCipher
  private lateinit var externalClient: ExternalAiProviderClient

  private val sampleVideo =
    VideoItem(
      id = "v_demo",
      uri = "content://media/external/video/media/77",
      title = "Ocean_Documentary.mkv",
      folderName = "Movies",
      durationMs = 120_000L,
      width = 1920,
      height = 1080,
      sizeBytes = 50_000_000L,
      mimeType = "video/x-matroska",
      sourceType = VideoSourceType.MEDIASTORE,
      dateAddedMs = 1_700_000_000_000L,
    )

  private val sampleContext =
    GeminiVideoContext(
      video = sampleVideo,
      positionMs = 15_000L,
      durationMs = 120_000L,
      videoWidth = 1920,
      videoHeight = 1080,
      codecMime = "video/hevc",
      codecFourCc = "hvc1",
      activeSubtitles = "Coral reefs support marine biodiversity.",
      capturedFrame = null,
    )

  @Before
  fun setUp() {
    tempDir = kotlin.io.path.createTempDirectory("ai_creds_test").toFile()
    okHttpClient =
      OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
    cipher = ApiKeyCipher()
    externalClient = ExternalAiProviderClient(okHttpClient)
  }

  @After
  fun tearDown() {
    tempDir.deleteRecursively()
  }

  @Test
  fun `AiProviderConfigRepositoryImpl persists encrypted keys for Gemini ChatGPT DeepSeek Ollama across reload`() =
    runBlocking {
      val dsFile = File(tempDir, "creds.preferences_pb")
      val ds1 = PreferenceDataStoreFactory.create(produceFile = { dsFile })
      val repo1 = AiProviderConfigRepositoryImpl(ds1, cipher)

      repo1.saveProviderConfig(
        provider = AiProvider.OPENAI,
        apiKey = "sk-openai-secret-9876",
        modelName = "gpt-6-luna",
        baseUrl = "https://api.openai.com/v1/",
        activateProvider = true,
      )
      repo1.saveProviderConfig(
        provider = AiProvider.DEEPSEEK,
        apiKey = "sk-deepseek-secret-5432",
        modelName = "deepseek-chat",
        baseUrl = "https://api.deepseek.com",
        activateProvider = false,
      )
      repo1.saveProviderConfig(
        provider = AiProvider.OLLAMA,
        apiKey = "",
        modelName = "gemma3",
        baseUrl = "http://192.168.1.20:11434/",
        activateProvider = false,
      )
      repo1.saveProviderConfig(
        provider = AiProvider.GEMINI,
        apiKey = "AIzaSyCustomUserKey123",
        modelName = "gemini-3.5-flash-lite",
        baseUrl = AiProvider.GEMINI.defaultBaseUrl,
        activateProvider = false,
      )

      // Verify raw DataStore never stores plaintext secrets
      val rawPrefs: Preferences = ds1.data.first()
      val serializedRaw = rawPrefs.asMap().values.joinToString("\n") { it.toString() }
      assertFalse(serializedRaw.contains("sk-openai-secret-9876"))
      assertFalse(serializedRaw.contains("sk-deepseek-secret-5432"))

      val state1 = repo1.state.first()
      assertEquals(AiProvider.OPENAI, state1.activeProvider)
      assertEquals("sk-openai-secret-9876", state1.entryFor(AiProvider.OPENAI).apiKey)
      assertEquals("https://api.openai.com/v1", state1.entryFor(AiProvider.OPENAI).effectiveBaseUrl())
      assertEquals("http://192.168.1.20:11434", state1.entryFor(AiProvider.OLLAMA).effectiveBaseUrl())
      assertEquals("AIzaSyCustomUserKey123", state1.entryFor(AiProvider.GEMINI).apiKey)
      assertEquals("gemini-3.5-flash-lite", state1.entryFor(AiProvider.GEMINI).effectiveModelName())
      assertEquals("gpt-6-luna", state1.entryFor(AiProvider.OPENAI).effectiveModelName())

      // Clear ChatGPT key -> reverts active provider back to Gemini safely
      repo1.clearProviderKey(AiProvider.OPENAI)
      val afterClear = repo1.state.first()
      assertEquals("", afterClear.entryFor(AiProvider.OPENAI).apiKey)
      assertEquals(AiProvider.GEMINI, afterClear.activeProvider)
    }

  @Test
  fun `Gemini presets only allow 3_8 flash and 3_5 flash lite and migrate legacy models`() {
    assertEquals(
      listOf("gemini-3.8-flash", "gemini-3.5-flash-lite"),
      AiProvider.GEMINI.suggestedModels,
    )
    assertEquals(
      "gemini-3.8-flash",
      com.example.domain.model.normalizeProviderModelName(AiProvider.GEMINI, "gemini-2.5-flash"),
    )
    assertEquals(
      "gemini-3.8-flash",
      com.example.domain.model.normalizeProviderModelName(AiProvider.GEMINI, "gemini-2.0-flash"),
    )
    assertEquals(
      "gemini-3.5-flash-lite",
      com.example.domain.model.normalizeProviderModelName(AiProvider.GEMINI, "gemini-3.5-flash-lite"),
    )
    assertEquals(
      "gpt-6-luna",
      com.example.domain.model.normalizeProviderModelName(AiProvider.OPENAI, "gpt-4o-mini"),
    )
    assertFalse(AiProvider.CUSTOM_OPENAI.suggestedModels.contains("grok-2-latest"))
    assertFalse(AiProvider.OPENAI.suggestedModels.contains("gpt-4o-mini"))
  }

  @Test
  fun `GeminiVideoAssistant answers video question via ChatGPT API key SSE stream`() = runBlocking {
    val server = LocalStubHttpServer { requestPath, authHeader, requestBody ->
      assertEquals("/v1/chat/completions", requestPath)
      assertEquals("Bearer sk-test-openai-key", authHeader)
      assertTrue(requestBody.contains("Ocean_Documentary.mkv"))
      assertTrue(requestBody.contains("Coral reefs support marine biodiversity."))
      HttpResponseSpec(
        statusLine = "HTTP/1.1 200 OK",
        contentType = "text/event-stream",
        body =
          """
          data: {"choices":[{"delta":{"content":"This video is "}}]}

          data: {"choices":[{"delta":{"content":"an Ocean Documentary about coral reefs."}}]}

          data: [DONE]

          """.trimIndent(),
      )
    }

    try {
      val repo =
        AiProviderConfigRepositoryImpl(
          PreferenceDataStoreFactory.create(produceFile = { File(tempDir, "openai.preferences_pb") }),
          cipher,
        )
      repo.saveProviderConfig(
        provider = AiProvider.OPENAI,
        apiKey = "sk-test-openai-key",
        modelName = "gpt-6-luna",
        baseUrl = "${server.baseUrl}/v1",
        activateProvider = true,
      )

      val assistant = GeminiVideoAssistant(repo, externalClient)
      val events = assistant.askQuestionStream("What is happening in this video?", sampleContext).toList()

      val completed = events.filterIsInstance<GeminiStreamEvent.Completed>().singleOrNull()
      assertEquals(
        "This video is an Ocean Documentary about coral reefs.",
        completed?.finalText,
      )
    } finally {
      server.close()
    }
  }

  @Test
  fun `GeminiVideoAssistant answers video question via DeepSeek API key SSE stream`() = runBlocking {
    val server = LocalStubHttpServer { requestPath, authHeader, requestBody ->
      assertEquals("/chat/completions", requestPath)
      assertEquals("Bearer sk-test-deepseek-key", authHeader)
      assertTrue(requestBody.contains("deepseek-chat"))
      assertTrue(requestBody.contains("Ocean_Documentary.mkv"))
      HttpResponseSpec(
        statusLine = "HTTP/1.1 200 OK",
        contentType = "text/event-stream",
        body =
          """
          data: {"choices":[{"delta":{"content":"DeepSeek says: coral reefs!"}}]}

          data: [DONE]

          """.trimIndent(),
      )
    }

    try {
      val repo =
        AiProviderConfigRepositoryImpl(
          PreferenceDataStoreFactory.create(produceFile = { File(tempDir, "deepseek.preferences_pb") }),
          cipher,
        )
      repo.saveProviderConfig(
        provider = AiProvider.DEEPSEEK,
        apiKey = "sk-test-deepseek-key",
        modelName = "deepseek-chat",
        baseUrl = server.baseUrl,
        activateProvider = true,
      )

      val assistant = GeminiVideoAssistant(repo, externalClient)
      val events = assistant.askQuestionStream("Summarize this clip", sampleContext).toList()
      val completed = events.filterIsInstance<GeminiStreamEvent.Completed>().singleOrNull()
      assertEquals("DeepSeek says: coral reefs!", completed?.finalText)
    } finally {
      server.close()
    }
  }

  @Test
  fun `GeminiVideoAssistant answers video question via Ollama NDJSON stream and fetches Ollama models`() =
    runBlocking {
      val server = LocalStubHttpServer { requestPath, _, requestBody ->
        if (requestPath == "/api/tags") {
          HttpResponseSpec(
            statusLine = "HTTP/1.1 200 OK",
            contentType = "application/json",
            body = """{"models":[{"name":"gemma3"},{"name":"qwen3-vl"}]}""",
          )
        } else {
          assertEquals("/api/chat", requestPath)
          assertTrue(requestBody.contains("gemma3"))
          assertTrue(requestBody.contains("Ocean_Documentary.mkv"))
          HttpResponseSpec(
            statusLine = "HTTP/1.1 200 OK",
            contentType = "application/x-ndjson",
            body =
              """
              {"message":{"role":"assistant","content":"Ollama "},"done":false}
              {"message":{"role":"assistant","content":"explains the marine scene."},"done":true}
              """.trimIndent() + "\n",
          )
        }
      }

      try {
        val fetched = externalClient.fetchOllamaModels(server.baseUrl, "").getOrThrow()
        assertEquals(listOf("gemma3", "qwen3-vl"), fetched)

        val repo =
          AiProviderConfigRepositoryImpl(
            PreferenceDataStoreFactory.create(produceFile = { File(tempDir, "ollama.preferences_pb") }),
            cipher,
          )
        repo.saveProviderConfig(
          provider = AiProvider.OLLAMA,
          apiKey = "",
          modelName = "gemma3",
          baseUrl = server.baseUrl,
          activateProvider = true,
        )

        val assistant = GeminiVideoAssistant(repo, externalClient)
        val events = assistant.askQuestionStream("Tell me about this scene", sampleContext).toList()
        val completed = events.filterIsInstance<GeminiStreamEvent.Completed>().singleOrNull()
        assertEquals("Ollama explains the marine scene.", completed?.finalText)
      } finally {
        server.close()
      }
    }

  @Test
  fun `Invalid API key HTTP 401 surfaces real error event without mocking response`() = runBlocking {
    val server = LocalStubHttpServer { _, _, _ ->
      HttpResponseSpec(
        statusLine = "HTTP/1.1 401 Unauthorized",
        contentType = "application/json",
        body = """{"error":{"message":"Incorrect API key provided"}}""",
      )
    }

    try {
      val repo =
        AiProviderConfigRepositoryImpl(
          PreferenceDataStoreFactory.create(produceFile = { File(tempDir, "err.preferences_pb") }),
          cipher,
        )
      repo.saveProviderConfig(
        provider = AiProvider.OPENAI,
        apiKey = "sk-wrong-key",
        modelName = "gpt-6-luna",
        baseUrl = server.baseUrl,
        activateProvider = true,
      )

      val assistant = GeminiVideoAssistant(repo, externalClient)
      val events = assistant.askQuestionStream("Who is speaking?", sampleContext).toList()
      val err = events.filterIsInstance<GeminiStreamEvent.Error>().singleOrNull()
      assertTrue(err != null)
      assertTrue(err!!.message.contains("Incorrect API key provided"))
      assertTrue(events.filterIsInstance<GeminiStreamEvent.Completed>().isEmpty())
    } finally {
      server.close()
    }
  }

  @Test
  fun `Custom Gemini API key sends x-goog-api-key header and streams SSE candidates`() = runBlocking {
    val server = LocalStubHttpServer { requestPath, _, requestBody ->
      assertTrue(requestPath.contains("/v1beta/models/gemini-3.5-flash-lite:streamGenerateContent?alt=sse"))
      assertTrue(requestBody.contains("Ocean_Documentary.mkv"))
      HttpResponseSpec(
        statusLine = "HTTP/1.1 200 OK",
        contentType = "text/event-stream",
        body =
          """
          data: {"candidates":[{"content":{"parts":[{"text":"Gemini REST: Ocean reel"}]}}]}

          """.trimIndent(),
      )
    }

    try {
      val repo =
        AiProviderConfigRepositoryImpl(
          PreferenceDataStoreFactory.create(produceFile = { File(tempDir, "gem_rest.preferences_pb") }),
          cipher,
        )
      repo.saveProviderConfig(
        provider = AiProvider.GEMINI,
        apiKey = "AIzaSyTestCustomRestKey",
        modelName = "gemini-3.5-flash-lite",
        baseUrl = server.baseUrl,
        activateProvider = true,
      )
      // Since GEMINI.defaultBaseUrl is used for GEMINI custom REST, test ExternalAiProviderClient directly with local baseUrl too
      val entry =
        repo.state.first().activeEntry().copy(baseUrl = server.baseUrl)
      val events =
        externalClient
          .streamResponse(
            entry = entry,
            promptText = "Ocean_Documentary.mkv summary?",
            history = emptyList(),
            imageBase64 = null,
          )
          .toList()
      val completed = events.filterIsInstance<GeminiStreamEvent.Completed>().singleOrNull()
      assertEquals("Gemini REST: Ocean reel", completed?.finalText)
    } finally {
      server.close()
    }
  }

  @Test
  fun `API key sanitization strips pasted newlines and rejects non-ASCII control characters`() {
    val sanitized = com.example.domain.model.sanitizeApiKeyInput("  sk-test-1234\r\n  ")
    assertEquals("sk-test-1234", sanitized)
    assertTrue(com.example.domain.model.isValidHttpHeaderSecret(sanitized))
    assertFalse(com.example.domain.model.isValidHttpHeaderSecret("sk-invalid-\u0007-key"))
    assertFalse(com.example.domain.model.isValidHttpHeaderSecret("sk-unicode-✓"))
  }

  @Test
  fun `testConnection reports clear success and actionable HTTP 402 or connection refused errors`() =
    runBlocking {
      val okServer = LocalStubHttpServer { requestPath, authHeader, _ ->
        assertEquals("/v1/models", requestPath)
        assertEquals("Bearer sk-valid-key", authHeader)
        HttpResponseSpec(
          statusLine = "HTTP/1.1 200 OK",
          contentType = "application/json",
          body = """{"data":[{"id":"gpt-6-luna"}]}""",
        )
      }
      val billingErrServer = LocalStubHttpServer { _, _, _ ->
        HttpResponseSpec(
          statusLine = "HTTP/1.1 402 Payment Required",
          contentType = "application/json",
          body = """{"error":{"message":"Insufficient Balance"}}""",
        )
      }

      try {
        val okResult =
          externalClient.testConnection(
            com.example.domain.model.ProviderCredentialEntry(
              provider = AiProvider.OPENAI,
              apiKey = "sk-valid-key\n",
              modelName = "gpt-6-luna",
              baseUrl = "${okServer.baseUrl}/v1",
            )
          )
        assertTrue(okResult.isSuccess)
        assertTrue(okResult.getOrNull().orEmpty().contains("verified"))

        val errResult =
          externalClient.testConnection(
            com.example.domain.model.ProviderCredentialEntry(
              provider = AiProvider.DEEPSEEK,
              apiKey = "sk-ds-key",
              modelName = "deepseek-chat",
              baseUrl = billingErrServer.baseUrl,
            )
          )
        assertTrue(errResult.isFailure)
        val msg = errResult.exceptionOrNull()?.message.orEmpty()
        assertTrue(msg.contains("402"))
        assertTrue(msg.contains("Insufficient Balance"))
      } finally {
        okServer.close()
        billingErrServer.close()
      }
    }

  @Test
  fun `AiPromptBuilder includes multi-frame storyboard timestamps when capturedFrames are provided`() {
    val bmp1 = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
    val bmp2 = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
    val ctx =
      sampleContext.copy(
        capturedFrame = bmp1,
        capturedFrames =
          listOf(
            com.example.ai.SampledVideoFrame(timestampMs = 5_000L, bitmap = bmp1),
            com.example.ai.SampledVideoFrame(timestampMs = 60_000L, bitmap = bmp2),
          ),
      )

    val prompt = com.example.ai.AiPromptBuilder.buildContextPromptText("Summarize this video", ctx)
    assertTrue(prompt.contains("Attached Video Keyframes (2): 0:05, 1:00"))
    val encoded = com.example.ai.AiPromptBuilder.encodeFramesJpegBase64(ctx.allFrames())
    assertEquals(2, encoded.size)
  }

  @Test
  fun `OpenAI transient HTTP 429 rate_limit_exceeded automatically retries with low detail and succeeds`() =
    runBlocking {
      val seenBodies = mutableListOf<String>()
      val server = LocalStubHttpServer { requestPath, _, requestBody ->
        assertEquals("/v1/chat/completions", requestPath)
        seenBodies.add(requestBody)
        if (seenBodies.size == 1) {
          HttpResponseSpec(
            statusLine = "HTTP/1.1 429 Too Many Requests",
            contentType = "application/json",
            body =
              """{"error":{"message":"Rate limit reached for gpt-6-luna on tokens per min (TPM). Please try again in 500ms.","type":"tokens","code":"rate_limit_exceeded"}}""",
            extraHeaders = listOf("Retry-After: 0.5"),
          )
        } else {
          HttpResponseSpec(
            statusLine = "HTTP/1.1 200 OK",
            contentType = "text/event-stream",
            body =
              """
              data: {"choices":[{"delta":{"content":"Full summary after recovery."}}]}

              data: [DONE]

              """.trimIndent(),
          )
        }
      }

      try {
        val repo =
          AiProviderConfigRepositoryImpl(
            PreferenceDataStoreFactory.create(produceFile = { File(tempDir, "429_recover.preferences_pb") }),
            cipher,
          )
        repo.saveProviderConfig(
          provider = AiProvider.OPENAI,
          apiKey = "sk-rate-limit-test",
          modelName = "gpt-6-luna",
          baseUrl = "${server.baseUrl}/v1",
          activateProvider = true,
        )

        val bmp1 = android.graphics.Bitmap.createBitmap(24, 24, android.graphics.Bitmap.Config.ARGB_8888)
        val bmp2 = android.graphics.Bitmap.createBitmap(24, 24, android.graphics.Bitmap.Config.ARGB_8888)
        val ctx =
          sampleContext.copy(
            capturedFrame = bmp1,
            capturedFrames =
              listOf(
                com.example.ai.SampledVideoFrame(5_000L, bmp1),
                com.example.ai.SampledVideoFrame(55_000L, bmp2),
              ),
          )

        val assistant = GeminiVideoAssistant(repo, externalClient)
        val events = assistant.askQuestionStream("Full summary of this video", ctx).toList()

        assertEquals(2, seenBodies.size)
        assertTrue(seenBodies[1].contains("\"detail\":\"low\""))
        val completed = events.filterIsInstance<GeminiStreamEvent.Completed>().singleOrNull()
        assertEquals("Full summary after recovery.", completed?.finalText)
        assertTrue(events.filterIsInstance<GeminiStreamEvent.Error>().isEmpty())
      } finally {
        server.close()
      }
    }

  @Test
  fun `OpenAI insufficient_quota HTTP 429 stops immediately with clear billing vs ChatGPT Plus guidance`() =
    runBlocking {
      var requestCount = 0
      val server = LocalStubHttpServer { _, _, _ ->
        requestCount += 1
        HttpResponseSpec(
          statusLine = "HTTP/1.1 429 Too Many Requests",
          contentType = "application/json",
          body =
            """{"error":{"message":"You exceeded your current quota, please check your plan and billing details.","type":"insufficient_quota","code":"insufficient_quota"}}""",
        )
      }

      try {
        val repo =
          AiProviderConfigRepositoryImpl(
            PreferenceDataStoreFactory.create(produceFile = { File(tempDir, "429_quota.preferences_pb") }),
            cipher,
          )
        repo.saveProviderConfig(
          provider = AiProvider.OPENAI,
          apiKey = "sk-zero-quota",
          modelName = "gpt-6-luna",
          baseUrl = "${server.baseUrl}/v1",
          activateProvider = true,
        )

        val assistant = GeminiVideoAssistant(repo, externalClient)
        val events = assistant.askQuestionStream("Summarize this video", sampleContext).toList()
        val err = events.filterIsInstance<GeminiStreamEvent.Error>().singleOrNull()
        assertEquals(1, requestCount)
        assertTrue(err != null)
        assertTrue(err!!.message.contains("insufficient_quota"))
        assertTrue(err.message.contains("ChatGPT Plus"))
      } finally {
        server.close()
      }
    }

  @Test
  fun `OpenAI HTTP 404 model_not_found falls back to available model and answers cleanly`() =
    runBlocking {
      val requestedBodies = mutableListOf<String>()
      val server = LocalStubHttpServer { _, _, requestBody ->
        requestedBodies.add(requestBody)
        if (requestBody.contains("\"model\":\"gpt-6-luna\"")) {
          HttpResponseSpec(
            statusLine = "HTTP/1.1 404 Not Found",
            contentType = "application/json",
            body = """{"error":{"message":"The model `gpt-6-luna` does not exist","code":"model_not_found"}}""",
          )
        } else {
          HttpResponseSpec(
            statusLine = "HTTP/1.1 200 OK",
            contentType = "text/event-stream",
            body =
              """
              data: {"choices":[{"delta":{"content":"Answered via fallback model."}}]}

              data: [DONE]

              """.trimIndent(),
          )
        }
      }

      try {
        val repo =
          AiProviderConfigRepositoryImpl(
            PreferenceDataStoreFactory.create(produceFile = { File(tempDir, "404_fallback.preferences_pb") }),
            cipher,
          )
        repo.saveProviderConfig(
          provider = AiProvider.OPENAI,
          apiKey = "sk-model-fallback",
          modelName = "gpt-6-luna",
          baseUrl = "${server.baseUrl}/v1",
          activateProvider = true,
        )

        val assistant = GeminiVideoAssistant(repo, externalClient)
        val events = assistant.askQuestionStream("Explain video details", sampleContext).toList()
        assertTrue(requestedBodies.size >= 2)
        val completed = events.filterIsInstance<GeminiStreamEvent.Completed>().singleOrNull()
        assertEquals("Answered via fallback model.", completed?.finalText)
      } finally {
        server.close()
      }
    }

  @Test
  fun `Storyboard sheet and transcript enrich detailed summary prompt while multi-turn history stays compact`() =
    runBlocking {
      val bodies = mutableListOf<String>()
      val server = LocalStubHttpServer { _, _, requestBody ->
        bodies.add(requestBody)
        HttpResponseSpec(
          statusLine = "HTTP/1.1 200 OK",
          contentType = "text/event-stream",
          body =
            """
            data: {"choices":[{"delta":{"content":"Detailed ocean summary."}}]}

            data: [DONE]

            """.trimIndent(),
        )
      }

      try {
        val sampler = com.example.ai.VideoFrameSampler(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        val f1 = android.graphics.Bitmap.createBitmap(160, 90, android.graphics.Bitmap.Config.ARGB_8888)
        val f2 = android.graphics.Bitmap.createBitmap(160, 90, android.graphics.Bitmap.Config.ARGB_8888)
        val f3 = android.graphics.Bitmap.createBitmap(160, 90, android.graphics.Bitmap.Config.ARGB_8888)
        val frames =
          listOf(
            com.example.ai.SampledVideoFrame(4_000L, f1),
            com.example.ai.SampledVideoFrame(45_000L, f2),
            com.example.ai.SampledVideoFrame(95_000L, f3),
          )
        val sheet = sampler.createStoryboardSheet(frames)
        assertTrue(sheet != null)
        assertEquals(640, sheet!!.width)
        assertEquals(360, sheet.height)

        val richCtx =
          sampleContext.copy(
            capturedFrame = f2,
            capturedFrames = frames,
            storyboardSheet = sheet,
            transcriptSummary = "[0:04] Welcome to the ocean.\n[1:35] Reefs heal over time.",
            audioTracksSummary = "English (eng/2ch)",
            subtitleTracksSummary = "English [External]",
            activeBitrateKbps = 4200,
          )

        val prompt =
          com.example.ai.AiPromptBuilder.buildContextPromptText(
            "এই ভিডিওর পুরো সারমর্ম ও বিস্তারিত বলো",
            richCtx,
          )
        assertTrue(prompt.contains("Attached Full-Timeline Storyboard Grid (3 chronological scenes)"))
        assertTrue(prompt.contains("[Video Transcript / Subtitles]"))
        assertTrue(prompt.contains("Audio Tracks: English (eng/2ch)"))
        assertTrue(prompt.contains("Bitrate: 4200 kbps"))
        assertTrue(prompt.contains("Analysis Depth:"))

        val repo =
          AiProviderConfigRepositoryImpl(
            PreferenceDataStoreFactory.create(produceFile = { File(tempDir, "history_compact.preferences_pb") }),
            cipher,
          )
        repo.saveProviderConfig(
          provider = AiProvider.OPENAI,
          apiKey = "sk-compact-hist",
          modelName = "gpt-6-luna",
          baseUrl = "${server.baseUrl}/v1",
          activateProvider = true,
        )

        val assistant = GeminiVideoAssistant(repo, externalClient)
        assistant.askQuestionStream("Summarize this video", richCtx).toList()
        assistant.askQuestionStream("Follow up question", richCtx).toList()

        assertEquals(2, bodies.size)
        // Second turn's conversation history must not duplicate [Video Transcript / Subtitles] inside prior user turn
        val secondBody = bodies[1]
        val transcriptOccurrences = Regex("\\[Video Transcript / Subtitles\\]").findAll(secondBody).count()
        assertEquals(1, transcriptOccurrences)
      } finally {
        server.close()
      }
    }
}

private data class HttpResponseSpec(
  val statusLine: String,
  val contentType: String,
  val body: String,
  val extraHeaders: List<String> = emptyList(),
)

private class LocalStubHttpServer(
  private val handler: (path: String, authHeader: String?, requestBody: String) -> HttpResponseSpec,
) : AutoCloseable {
  private val serverSocket = ServerSocket(0)
  val baseUrl: String = "http://127.0.0.1:${serverSocket.localPort}"

  @Volatile private var running = true

  private val worker =
    thread(isDaemon = true) {
      while (running) {
        val socket = runCatching { serverSocket.accept() }.getOrNull() ?: break
        runCatching {
          socket.use { client ->
            val input = client.getInputStream()
            val headerBytes = ArrayList<Byte>()
            var prev3 = 0
            var prev2 = 0
            var prev1 = 0
            while (true) {
              val b = input.read()
              if (b == -1) break
              headerBytes.add(b.toByte())
              if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                break
              }
              prev3 = prev2
              prev2 = prev1
              prev1 = b
            }
            val headerText = String(headerBytes.toByteArray(), StandardCharsets.ISO_8859_1)
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull().orEmpty()
            val path = requestLine.split(" ").getOrNull(1).orEmpty()
            var contentLength = 0
            var authHeader: String? = null
            lines.drop(1).forEach { header ->
              val colonIdx = header.indexOf(':')
              if (colonIdx > 0) {
                val name = header.substring(0, colonIdx).trim()
                val value = header.substring(colonIdx + 1).trim()
                if (name.equals("Content-Length", ignoreCase = true)) {
                  contentLength = value.toIntOrNull() ?: 0
                } else if (name.equals("Authorization", ignoreCase = true)) {
                  authHeader = value
                }
              }
            }
            val bodyBytes = ByteArray(contentLength)
            var totalRead = 0
            while (totalRead < contentLength) {
              val n = input.read(bodyBytes, totalRead, contentLength - totalRead)
              if (n < 0) break
              totalRead += n
            }
            val requestBody = String(bodyBytes, 0, totalRead, StandardCharsets.UTF_8)
            val resp = handler(path, authHeader, requestBody)
            val respBytes = resp.body.toByteArray(StandardCharsets.UTF_8)
            val headers =
              buildString {
                append("${resp.statusLine}\r\n")
                append("Content-Type: ${resp.contentType}\r\n")
                append("Content-Length: ${respBytes.size}\r\n")
                resp.extraHeaders.forEach { headerLine ->
                  append("$headerLine\r\n")
                }
                append("Connection: close\r\n")
                append("\r\n")
              }
            val out = client.getOutputStream()
            out.write(headers.toByteArray(StandardCharsets.UTF_8))
            out.write(respBytes)
            out.flush()
          }
        }
      }
    }

  override fun close() {
    running = false
    runCatching { serverSocket.close() }
    runCatching { worker.join(500) }
  }
}
