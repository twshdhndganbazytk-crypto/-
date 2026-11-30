package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.preferences.AssistantPersonality
import com.example.data.repository.ConversationHistoryRepository
import com.example.data.repository.PlannerRepository
import com.example.data.repository.RoomConversationHistoryRepository
import com.example.domain.assistant.AIAvailabilityManager
import com.example.domain.assistant.AIEngine
import com.example.domain.assistant.AiInferenceResult
import com.example.domain.assistant.AiPromptRequest
import com.example.domain.assistant.AiProvider
import com.example.domain.assistant.AiStreamEvent
import com.example.domain.assistant.AssistantPromptInput
import com.example.domain.assistant.AssistantSystemStatus
import com.example.domain.assistant.ContextManager
import com.example.domain.assistant.ConversationEngine
import com.example.domain.assistant.ConversationManager
import com.example.domain.assistant.ConversationMemory
import com.example.domain.assistant.DailyReviewEngine
import com.example.domain.assistant.ErrorHandler
import com.example.domain.assistant.FirebaseAiProvider
import com.example.domain.assistant.GoalManagementEngine
import com.example.domain.assistant.HabitEngine
import com.example.domain.assistant.IntentDetectionEngine
import com.example.domain.assistant.MemoryContext
import com.example.domain.assistant.MemoryManager
import com.example.domain.assistant.MessageManager
import com.example.domain.assistant.PlanningEngine
import com.example.domain.assistant.PromptManager
import com.example.domain.assistant.PromptTurn
import com.example.domain.assistant.RecommendationEngine
import com.example.domain.assistant.ResponseGenerator
import com.example.domain.assistant.TaskManagementEngine
import com.example.domain.assistant.WeeklyReviewEngine
import com.example.features.assistant.AssistantScreen
import com.example.features.assistant.parseAssistantRichText
import com.example.presentation.ChatViewModel
import com.example.ui.theme.PlanYarTheme
import com.example.utilities.PersianTextUtils
import com.example.utilities.ServiceAvailabilityProvider
import com.google.firebase.ai.type.TextPart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PersianAiQualityAndStreamingRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var plannerRepository: PlannerRepository
    private lateinit var historyRepository: ConversationHistoryRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        plannerRepository = PlannerRepository(db)
        historyRepository = RoomConversationHistoryRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun buildStack(aiProvider: AiProvider): Triple<ConversationManager, ConversationEngine, MutableStateFlow<Boolean>> {
        val onlineFlow = MutableStateFlow(true)
        val networkProvider = object : ServiceAvailabilityProvider {
            override val isAvailable: StateFlow<Boolean> = onlineFlow
            override fun refresh(): Boolean = onlineFlow.value
        }
        val errorHandler = ErrorHandler()
        val promptManager = PromptManager()
        val availabilityManager = AIAvailabilityManager(networkProvider, aiProvider)
        val aiEngine = AIEngine(aiProvider, availabilityManager, errorHandler)
        val conversationMemory = ConversationMemory(historyRepository)
        val messageManager = MessageManager(historyRepository, conversationMemory)
        val memoryManager = MemoryManager(plannerRepository)
        val contextManager = ContextManager(plannerRepository, memoryManager, conversationMemory)
        val responseGenerator = ResponseGenerator(
            aiProvider = aiProvider,
            promptManager = promptManager,
            errorHandler = errorHandler,
            aiEngine = aiEngine
        )
        val conversationEngine = ConversationEngine(
            memoryManager = memoryManager,
            contextManager = contextManager,
            intentEngine = IntentDetectionEngine(aiProvider),
            planningEngine = PlanningEngine(plannerRepository),
            taskEngine = TaskManagementEngine(plannerRepository, null),
            habitEngine = HabitEngine(plannerRepository),
            goalEngine = GoalManagementEngine(plannerRepository),
            dailyReviewEngine = DailyReviewEngine(plannerRepository),
            weeklyReviewEngine = WeeklyReviewEngine(plannerRepository),
            recommendationEngine = RecommendationEngine(plannerRepository),
            responseGenerator = responseGenerator,
            availabilityProvider = networkProvider
        )
        val manager = ConversationManager(
            historyRepository = historyRepository,
            messageManager = messageManager,
            conversationMemory = conversationMemory,
            contextManager = contextManager,
            conversationEngine = conversationEngine,
            availabilityManager = availabilityManager,
            errorHandler = errorHandler
        )
        return Triple(manager, conversationEngine, onlineFlow)
    }

    @Test
    fun buildStructuredHistory_enforcesAlternatingUserModelRolesAndBounds() {
        val rawTurns = listOf(
            PromptTurn(isFromUser = false, text = "سلام اولیه دستیار"),
            PromptTurn(isFromUser = true, text = "   "),
            PromptTurn(isFromUser = true, text = "پیام اول کاربر"),
            PromptTurn(isFromUser = true, text = "توضیح تکمیلی کاربر"),
            PromptTurn(isFromUser = false, text = "پاسخ اول مدل"),
            PromptTurn(isFromUser = false, text = "پاسخ دوم مدل"),
            PromptTurn(isFromUser = true, text = "سؤال بی‌پاسخ مانده آخر")
        )

        val structured = FirebaseAiProvider.buildStructuredHistory(rawTurns, maxTurns = 12)
        assertEquals(2, structured.size)
        assertEquals("user", structured[0].role)
        assertEquals("model", structured[1].role)

        val userText = structured[0].parts.filterIsInstance<TextPart>().joinToString("") { it.text }
        val modelText = structured[1].parts.filterIsInstance<TextPart>().joinToString("") { it.text }
        assertTrue(userText.contains("پیام اول کاربر"))
        assertTrue(userText.contains("توضیح تکمیلی کاربر"))
        assertTrue(modelText.contains("پاسخ اول مدل"))
        assertTrue(modelText.contains("پاسخ دوم مدل"))

        val manyTurns = (1..20).map { idx ->
            PromptTurn(isFromUser = idx % 2 == 1, text = "نوبت $idx")
        }
        val bounded = FirebaseAiProvider.buildStructuredHistory(manyTurns, maxTurns = 6)
        assertTrue(bounded.size <= 6)
        assertEquals("user", bounded.first().role)
        assertEquals("model", bounded.last().role)
    }

    @Test
    fun promptManager_buildPromptRequest_isolatesPersianSystemInstructionAndAvoidsEnglishLeakage() {
        val promptManager = PromptManager()
        val input = AssistantPromptInput(
            question = "چه چیزی را دوست دارم؟",
            context = MemoryContext(
                userName = "مجتبی",
                todayJalali = "۱۴۰۵/۰۹/۰۹",
                recentConversation = listOf(
                    AssistantMessageEntity(id = 1L, sessionId = 7L, text = "من برنامه‌ریزی روزانه را دوست دارم.", isFromUser = true, timestamp = 100L),
                    AssistantMessageEntity(id = 2L, sessionId = 7L, text = "چه عادت خوبی!", isFromUser = false, timestamp = 200L)
                ),
                appSnapshotSummary = "هدف فعال: ۰",
                sessionId = 7L,
                conversationFacts = mapOf("user_name" to "مجتبی"),
                conversationNotes = listOf("من برنامه‌ریزی روزانه را دوست دارم.")
            ),
            toolResult = null,
            instructions = "",
            detectedLanguage = "fa",
            personality = AssistantPersonality.MOTIVATIONAL
        )

        val req = promptManager.buildPromptRequest(input, displayName = "مجتبی")
        assertEquals(FirebaseAiProvider.CANONICAL_PERSIAN_SYSTEM_INSTRUCTION, req.systemInstruction)
        assertEquals(2, req.turns.size)
        assertTrue(req.turns[0].isFromUser)
        assertFalse(req.turns[1].isFromUser)
        assertTrue(req.contextBlock.contains("من برنامه‌ریزی روزانه را دوست دارم."))
        assertFalse(req.contextBlock.contains("Warm, encouraging"))
        assertFalse(req.contextBlock.contains("Respond naturally"))
        assertTrue(req.contextBlock.contains("فارسی طبیعی، روان، معیار و دقیق"))
    }

    @Test
    fun intentDetectionAndNinePersianScenarios_routeAccuratelyWithoutFalseHijacks() = runTest {
        val capturedRequests = mutableListOf<AiPromptRequest>()
        var remoteIntentCalled = false
        val recordingAi = object : AiProvider {
            override val providerName: String = "RecordingTestGemini"
            override val isConfigured: Boolean = true
            override suspend fun detectStructuredIntent(prompt: String): String? {
                remoteIntentCalled = true
                return null
            }

            override suspend fun generateReply(prompt: String): String = "پاسخ نمونه"

            override fun generateReplyStream(request: AiPromptRequest): Flow<AiStreamEvent> = flow {
                capturedRequests.add(request)
                val q = request.currentUserMessage
                val answer = when {
                    q == "سلام" -> "سلام! چطور می‌توانم کنارتان باشم؟"
                    q.contains("معرفی کن") -> "من دستیار هوشمند همراه تک۱ هستم و در برنامه‌ریزی و پاسخ به پرسش‌ها کنارتانم."
                    q.contains("پایتخت فرانسه") -> "پایتخت کشور فرانسه شهر پاریس است."
                    q.contains("سیستم‌عامل") -> "سیستم‌عامل منابع سخت‌افزار را مدیریت می‌کند، در حالی که نرم‌افزار کاربردی نیاز مشخص کاربر را انجام می‌دهد."
                    q.contains("هوش مصنوعی") -> "هوش مصنوعی مفهوم کلی ساخت سیستم‌های هوشمند است و یادگیری ماشین یکی از زیرشاخه‌های آن است."
                    q.contains("چه چیزی را دوست دارم") -> {
                        val hasNote = request.contextBlock.contains("برنامه‌ریزی روزانه") ||
                            request.turns.any { it.text.contains("برنامه‌ریزی روزانه") }
                        if (hasNote) "شما گفتید که برنامه‌ریزی روزانه را دوست دارید." else "هنوز اشاره‌ای نکرده‌اید."
                    }
                    else -> "توضیح کامل درباره: $q"
                }
                emit(AiStreamEvent.Delta(answer, answer))
                emit(AiStreamEvent.Completed(answer))
            }
        }

        val (manager, _, _) = buildStack(recordingAi)
        val intentEngine = IntentDetectionEngine(recordingAi)

        // Check local & full routing of general non-planner queries without triggering remote planner hijack
        val generalPrompts = listOf(
            "سلام",
            "خودت را در دو جمله معرفی کن.",
            "پایتخت فرانسه کجاست؟",
            "تفاوت بین سیستم‌عامل و نرم‌افزار کاربردی را ساده توضیح بده.",
            "تفاوت هوش مصنوعی و یادگیری ماشین چیست؟",
            "من برنامه‌ریزی روزانه را دوست دارم.",
            "چه چیزی را دوست دارم؟",
            "لطفاً مرحله‌به‌مرحله بگو چطور برای امتحان دو هفته آینده درس بخوانم و هر روز چند ساعت مطالعه کنم؟"
        )
        for (prompt in generalPrompts) {
            val detected = intentEngine.detect(prompt, lastAssistantText = null, allowRemoteModel = true)
            assertFalse("Should not require DB tool for: $prompt (got ${detected.tool})", detected.requiresTool)
        }
        assertFalse("General Persian prompts should bypass remote tool classifier", remoteIntentCalled)

        // Scenario 5: «برای فردا یک برنامه روزانه تنظیم کن.» -> DAILY_PLAN with honest empty schedule suggestions
        val tomorrowPlanIntent = intentEngine.detect("برای فردا یک برنامه روزانه تنظیم کن.", lastAssistantText = null, allowRemoteModel = false)
        assertEquals("DAILY_PLAN", tomorrowPlanIntent.tool)
        assertTrue(tomorrowPlanIntent.requiresTool)

        val planChatId = manager.createConversation("آزمون برنامه فردا")
        val planReply = manager.sendMessage(planChatId, "برای فردا یک برنامه روزانه تنظیم کن.", personality = AssistantPersonality.CONCISE)
        assertFalse(planReply.isError)
        assertTrue(capturedRequests.last().contextBlock.contains("در پایگاه‌داده تغییری ثبت نشد"))
        assertTrue(capturedRequests.last().contextBlock.contains("صبح"))

        // Multi-turn preference recall: «من برنامه‌ریزی روزانه را دوست دارم.» -> «چه چیزی را دوست دارم؟»
        val prefChatId = manager.createConversation("آزمون ترجیح شخصی")
        val r1 = manager.sendMessage(prefChatId, "من برنامه‌ریزی روزانه را دوست دارم.", personality = AssistantPersonality.CONCISE)
        assertEquals(null, r1.pendingActionType)
        val memSnap = manager.conversationMemory.getSnapshot(prefChatId)
        assertTrue(memSnap.notes.any { it.contains("برنامه‌ریزی روزانه") })

        val r2 = manager.sendMessage(prefChatId, "چه چیزی را دوست دارم؟", personality = AssistantPersonality.CONCISE)
        assertTrue(r2.text.contains("برنامه‌ریزی روزانه"))
        val turn2Req = capturedRequests.last()
        assertEquals(2, turn2Req.turns.size)
        assertTrue(turn2Req.turns[0].isFromUser)
        assertFalse(turn2Req.turns[1].isFromUser)
    }

    @Test
    fun duplicateUserMessageAndEchoGuard_preserveHistoryAndRejectVerbatimEcho() = runTest {
        val contextManager = ContextManager(
            repository = plannerRepository,
            memoryManager = MemoryManager(plannerRepository),
            conversationMemory = ConversationMemory(historyRepository)
        )
        val chatId = historyRepository.createConversation("آزمون تکرار")
        val m1 = historyRepository.saveMessage(AssistantMessageEntity(sessionId = chatId, text = "درست جواب بده", isFromUser = true, timestamp = 100L))
        historyRepository.saveMessage(AssistantMessageEntity(sessionId = chatId, text = "باشه، حتماً دقیق‌تر توضیح می‌دهم.", isFromUser = false, timestamp = 200L))
        historyRepository.saveMessage(AssistantMessageEntity(sessionId = chatId, text = "درست جواب بده", isFromUser = true, timestamp = 300L))

        val ctx = contextManager.buildContext(userMessage = "درست جواب بده", userName = null, sessionId = chatId)
        assertTrue("Earlier identical user turn m1 must remain in recentConversation", ctx.recentConversation.any { it.id == m1 })
        assertEquals(2, ctx.recentConversation.size)

        // ResponseGenerator.validate must reject verbatim echo of user's message
        val generator = ResponseGenerator()
        val samplePrompt = AssistantPromptInput(
            question = "تو کی هستی؟",
            context = MemoryContext(
                userName = null,
                todayJalali = "۱۴۰۵/۰۹/۰۹",
                recentConversation = emptyList(),
                appSnapshotSummary = ""
            ),
            toolResult = null,
            instructions = ""
        )
        assertEquals("", generator.validate("تو کی هستی؟", samplePrompt))
        assertEquals("", generator.validate("دستیار: تو کی هستی؟", samplePrompt))
        assertEquals(
            "من دستیار همراه تک۱ هستم.",
            generator.validate("دستیار: من دستیار همراه تک۱ هستم.", samplePrompt)
        )
    }

    @Test
    fun streamingPipeline_streamsDeltasClearsBufferAndHandlesMidStreamFailureHonestly() = runTest {
        var shouldFailMidStream = false
        val streamingFakeAi = object : AiProvider {
            override val providerName: String = "StreamingFakeGemini"
            override val isConfigured: Boolean = true
            override suspend fun detectStructuredIntent(prompt: String): String? = null
            override suspend fun generateReply(prompt: String): String? = null
            override fun generateReplyStream(request: AiPromptRequest): Flow<AiStreamEvent> = flow {
                emit(AiStreamEvent.Delta("سلام ", "سلام "))
                delay(15)
                if (shouldFailMidStream) {
                    emit(AiStreamEvent.Failed(AiInferenceResult.Failure(IOException("stream cut"))))
                    return@flow
                }
                emit(AiStreamEvent.Delta("سلام مجتبی!", "مجتبی!"))
                emit(AiStreamEvent.Completed("سلام مجتبی!"))
            }
        }

        val (manager, engine, _) = buildStack(streamingFakeAi)
        val onlineProvider = object : ServiceAvailabilityProvider {
            override val isAvailable: StateFlow<Boolean> = MutableStateFlow(true)
            override fun refresh(): Boolean = true
        }
        val chatId = manager.createConversation("آزمون استریم")
        val streamedChunks = mutableListOf<String>()

        val okReply = manager.sendMessage(
            conversationId = chatId,
            userMessage = "سلام",
            onStreamingChunk = { streamedChunks.add(it) }
        )
        assertFalse(okReply.isError)
        assertEquals("سلام مجتبی!", okReply.text)
        assertEquals(listOf("سلام", "سلام مجتبی!"), streamedChunks.map { it.trim() })
        assertEquals(2, historyRepository.getAllMessages(chatId).size)

        // Verify mid-stream failure returns honest error and does NOT persist partial text as valid assistant message
        shouldFailMidStream = true
        val errReply = manager.sendMessage(
            conversationId = chatId,
            userMessage = "یک توضیح بده",
            onStreamingChunk = {}
        )
        assertTrue(errReply.isError)
        assertEquals(AssistantSystemStatus.ERROR, manager.systemStatus.value)
        assertFalse(errReply.text == "سلام ")

        // Verify ChatViewModel keeps streamingReplyText empty at rest and after new session
        shouldFailMidStream = false
        val viewModel = ChatViewModel(
            repository = plannerRepository,
            conversationEngine = engine,
            availabilityProvider = onlineProvider,
            conversationManager = manager
        )
        assertEquals("", viewModel.streamingReplyText.value)
        viewModel.startNewSession()
        assertEquals("", viewModel.streamingReplyText.value)
    }

    @Test
    fun persianRichTextBidiAndUi_renderStreamingBubbleDistinctlyAndPreserveZwnj() {
        val rawStored = "# راهنمای برنامه\n- برای **شروع** فایل `MainActivity.kt` و https://example.com را ببین.\n- ما می‌خواهیم برنامه‌ریزی دقیقی داشته باشیم."
        val annotated = parseAssistantRichText(rawStored)
        val rendered = annotated.text

        // ZWNJ preserved without corruption
        assertTrue(rendered.contains("می‌خواهیم"))
        assertTrue(rendered.contains("برنامه‌ریزی"))
        // Embedded LTR/code/URL tokens isolated with Unicode PDI/LRI markers (\u2066...\u2069)
        assertTrue(rendered.contains("\u2066MainActivity.kt\u2069"))
        assertTrue(rendered.contains("\u2066https://example.com\u2069"))
        // Stored raw string stays completely untouched
        assertFalse(rawStored.contains('\u2066'))
        assertTrue(PersianTextUtils.containsPersian(rawStored))

        // Compose UI check: historical user bubble, streaming assistant bubble, and empty input composer remain cleanly isolated
        val existingMessages = listOf(
            AssistantMessageEntity(id = 1L, sessionId = 1L, text = "تفاوت سیستم‌عامل و نرم‌افزار کاربردی چیست؟", isFromUser = true)
        )
        composeTestRule.setContent {
            PlanYarTheme {
                AssistantScreen(
                    messages = existingMessages,
                    isThinking = true,
                    streamingReplyText = "سیستم‌عامل سخت‌افزار را مدیریت می‌کند و برای مثال `Kernel` هسته آن است.",
                    isServiceAvailable = true,
                    onSendMessage = {},
                    onClearHistory = {},
                    onBack = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("assistant_user_bubble").assertIsDisplayed()
        composeTestRule.onNodeWithTag("assistant_streaming_bubble").assertIsDisplayed()
        composeTestRule.onNodeWithTag("assistant_input_field").assertIsDisplayed()
        composeTestRule.onNodeWithText("تفاوت سیستم‌عامل و نرم‌افزار کاربردی چیست؟", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("سیستم‌عامل سخت‌افزار را مدیریت می‌کند", substring = true).assertIsDisplayed()
    }
}
