package com.example.domain.assistant

import android.util.Log
import com.example.domain.OfflineAssistantEngine
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "GeminiAssistantModel"

class GeminiAssistantModel(
    private val offlineFallback: OfflineAssistantEngine? = null,
    private val recentAssistantMessageProvider: (suspend () -> String?)? = null
) : AssistantModel {

    // Lazy fast structured intent classifier
    private val intentModel by lazy {
        val intentSchema = Schema.obj(
            properties = mapOf(
                "intentType" to Schema.string(
                    description = "High-level intent category: CHAT, QUESTION, PLANNING, or DATABASE_ACTION"
                ),
                "requiresTool" to Schema.boolean(
                    description = "True ONLY when the user provides enough concrete details to create/modify/split a goal/task/habit/routine or asks for live summary/unfinished/schedule data. False for capability questions like 'میتونی هدف ثبت کنی؟' or missing titles."
                ),
                "tool" to Schema.string(
                    description = "Tool name: CREATE_GOAL, CREATE_TASK, CREATE_HABIT, CREATE_ROUTINE, COMPLETE_TASK, DELETE_TASK, SPLIT_GOAL, QUERY_SUMMARY, QUERY_UNFINISHED, QUERY_SCHEDULE, or NONE"
                ),
                "title" to Schema.string(
                    description = "Extracted concise title of goal, task, habit, or routine"
                ),
                "daysFromNow" to Schema.integer(
                    description = "Offset in days from today (0 for today, 1 for tomorrow, 7 for a week, 30 for a month)"
                ),
                "time" to Schema.string(
                    description = "Time in HH:MM 24-hour format"
                ),
                "priority" to Schema.integer(
                    description = "Priority 1 (low), 2 (medium), 3 (high)"
                ),
                "frequency" to Schema.string(
                    description = "Habit frequency: DAILY or WEEKLY"
                ),
                "goalId" to Schema.integer(
                    description = "Target goal ID if mentioned"
                ),
                "taskId" to Schema.integer(
                    description = "Target task ID if mentioned"
                ),
                "subtasks" to Schema.array(
                    items = Schema.string(),
                    description = "Subtasks if splitting a goal"
                )
            ),
            optionalProperties = listOf(
                "tool", "title", "daysFromNow", "time", "priority", "frequency", "goalId", "taskId", "subtasks"
            )
        )

        val config = generationConfig {
            responseMimeType = "application/json"
            responseSchema = intentSchema
            temperature = 0.1f
        }

        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = config
        )
    }

    // Primary conversational generator
    private val responseModel by lazy {
        val config = generationConfig {
            temperature = 0.65f
        }
        Firebase.ai.generativeModel(
            modelName = "gemini-3.8-flash",
            systemInstruction = content { text(FirebaseAiProvider.CANONICAL_PERSIAN_SYSTEM_INSTRUCTION) },
            generationConfig = config
        )
    }

    // Fast backup conversational generator if primary fails transiently
    private val liteResponseModel by lazy {
        val config = generationConfig {
            temperature = 0.65f
        }
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            systemInstruction = content { text(FirebaseAiProvider.CANONICAL_PERSIAN_SYSTEM_INSTRUCTION) },
            generationConfig = config
        )
    }

    override suspend fun detectIntent(userMessage: String): DetectedIntent {
        val trimmed = userMessage.trim()
        val normalized = PersianTextUtils.toEnglishDigits(trimmed)
        val lastAssistantText = runCatching { recentAssistantMessageProvider?.invoke() }.getOrNull()

        // Fast-path greetings (0ms latency)
        if (isPureGreeting(normalized)) {
            return DetectedIntent(intentType = "CHAT", requiresTool = false, tool = null)
        }

        // Fast-path capability questions without concrete title ("میتونی برام هدف ثبت کنی")
        if (isCapabilityQuestionWithoutDetails(normalized)) {
            return DetectedIntent(intentType = "PLANNING", requiresTool = false, tool = null)
        }

        val hasPendingForm = lastAssistantText != null && (
            lastAssistantText.contains("عنوان هدف") ||
                lastAssistantText.contains("عنوان کار یا فعالیت") ||
                lastAssistantText.contains("نام عادت")
            )

        // Skip remote intent classification for pure general-knowledge/coding/ChatGPT queries
        if (!hasPendingForm && !hasPlannerActionCue(normalized)) {
            return DetectedIntent(intentType = "CHAT", requiresTool = false, tool = null)
        }

        val todayJalali = JalaliCalendar.formatEpochDayWithWeekday(JalaliCalendar.todayEpochDay())

        return try {
            withTimeout(15_000L) {
                val contextHint = if (!lastAssistantText.isNullOrBlank()) {
                    "پیام قبلی دستیار: \"$lastAssistantText\""
                } else {
                    "پیام قبلی دستیار: ندارد"
                }

                val analysisPrompt = """
                    تحلیل نیت (Intent Detection) برای اپلیکیشن برنامه‌ریزی «همراه تک1»:
                    تاریخ امروز: $todayJalali
                    $contextHint
                    پیام فعلی کاربر: "$trimmed"

                    قوانین مهم:
                    1. اگر کاربر فقط می‌پرسد آیا می‌توانی کاری بکنی (مثل «میتونی برام هدف ثبت کنی» یا «یه کار جدید به برنامه‌م اضافه کن» یا «کمکم کن یه عادت جدید بسازم») و هنوز عنوان مشخصی نداده، requiresTool را false و tool را NONE بگذار تا دستیار ابتدا جزئیات را بپرسد.
                    2. اگر در پیام قبلی دستیار از کاربر عنوان/تاریخ هدف یا کار یا عادت خواسته شده و الان کاربر اطلاعات را داده، ابزار مناسب را انتخاب کن و عنوان و زمان/روز را استخراج کن.
                    3. ابزارها:
                       - CREATE_GOAL: ثبت هدف (باید title مشخص باشد)
                       - CREATE_TASK: ثبت کار/فعالیت (باید title مشخص باشد)
                       - CREATE_HABIT: ساخت عادت (باید title مشخص باشد)
                       - CREATE_ROUTINE: ساخت روتین (باید title مشخص باشد)
                       - COMPLETE_TASK: تیک زدن/انجام کار
                       - DELETE_TASK: حذف کار
                       - SPLIT_GOAL: تقسیم هدف به کارهای کوچک (در subtasks لیست 4 مرحله عملی بده)
                       - QUERY_SUMMARY: گزارش عملکرد / خلاصه پیشرفت
                       - QUERY_UNFINISHED: کارهای انجام نشده
                       - QUERY_SCHEDULE: پیشنهاد برنامه سبک / روزانه / هفتگی
                       - NONE: پرسش عمومی، علمی، برنامه‌نویسی، احوالپرسی یا مکالمه‌ای بدون نیاز به ابزار.
                """.trimIndent()

                val response = intentModel.generateContent(analysisPrompt)
                val jsonStr = response.text ?: return@withTimeout detectLocalIntentFallback(trimmed, lastAssistantText)
                val json = JSONObject(jsonStr)
                val requiresTool = json.optBoolean("requiresTool", false)
                val tool = json.optString("tool", "NONE").takeIf { it.isNotBlank() && it.uppercase() != "NONE" }
                val title = json.optString("title", "").trim()

                // Safety guard: do not invoke CREATE_* tools with blank titles
                val isCreateTool = tool?.startsWith("CREATE_") == true
                val validToolExecution = requiresTool && tool != null && (!isCreateTool || title.isNotBlank())

                val intentType = json.optString("intentType", if (validToolExecution) "DATABASE_ACTION" else "CHAT")
                DetectedIntent(
                    intentType = intentType,
                    requiresTool = validToolExecution,
                    tool = if (validToolExecution) tool else null,
                    parametersJson = jsonStr
                )
            }
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "Intent detection timed out, using local intent fallback", e)
            detectLocalIntentFallback(trimmed, lastAssistantText)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Intent detection failed, using local intent fallback: ${e.message}", e)
            detectLocalIntentFallback(trimmed, lastAssistantText)
        }
    }

    override suspend fun generate(prompt: AssistantPromptInput): String {
        val displayName = resolveDisplayName(prompt.context.userName)
        val turns = prompt.context.recentConversation
            .filter { !it.isError && it.text.isNotBlank() }
            .map { PromptTurn(it.isFromUser, it.text) }
        val history = FirebaseAiProvider.buildStructuredHistory(turns)

        val toolBlock = prompt.toolResult?.let {
            """
            نتیجه اجرای ابزار در پایگاه‌داده برنامه:
            - وضعیت اجرا: ${if (it.executed) "موفق" else "پیشنهادی / نیازمند اطلاعات بیشتر"}
            - گزارش ابزار: ${it.summaryText}
            """.trimIndent()
        } ?: "هیچ ابزاری در این نوبت اجرا نشده است."

        val userDisplayHint = displayName?.let { "نام کاربر: $it" } ?: "نام کاربر: مشخص نیست"

        val currentTurnPrompt = """
            [زمینه و اطلاعات جاری]
            دستورالعمل: ${prompt.instructions}
            $userDisplayHint
            وضعیت زنده برنامه کاربر:
            ${prompt.context.appSnapshotSummary}

            $toolBlock

            [پیام فعلی کاربر]
            ${prompt.question}
        """.trimIndent()

        try {
            val response = withTimeout(45_000L) {
                responseModel.startChat(history = history).sendMessage(currentTurnPrompt)
            }
            val text = response.text
            if (!text.isNullOrBlank()) {
                return text
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Primary gemini-3.8-flash failed, trying gemini-3.5-flash-lite: ${e.message}", e)
        }

        // Secondary Gemini fallback with flash-lite
        try {
            val liteResponse = withTimeout(30_000L) {
                liteResponseModel.startChat(history = history).sendMessage(currentTurnPrompt)
            }
            val text = liteResponse.text
            if (!text.isNullOrBlank()) {
                return text
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Backup generation timed out", e)
        } catch (e: Exception) {
            Log.e(TAG, "Backup generation failed: ${e.message}", e)
        }

        return fallbackResponse(prompt)
    }

    override suspend fun validate(answer: String, prompt: AssistantPromptInput): String {
        var cleaned = answer.trim()

        if (cleaned.startsWith("```") && cleaned.endsWith("```")) {
            cleaned = cleaned
                .removePrefix("```markdown")
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
        }

        // Strip accidental speaker prefix if model emitted one
        cleaned = cleaned
            .removePrefix("دستیار:")
            .removePrefix("TAK1 GPT:")
            .trim()

        if (cleaned.isBlank()) {
            return fallbackResponse(prompt)
        }

        val tool = prompt.toolResult
        if (tool != null && !tool.executed && cleaned.contains("با موفقیت ثبت شد")) {
            return tool.summaryText
        }

        return cleaned
    }

    private fun isPureGreeting(normalized: String): Boolean {
        val clean = normalized.replace("!", "").replace("؟", "").replace(".", "").trim()
        return clean in setOf(
            "سلام",
            "سلام خوبی",
            "سلام وقت بخیر",
            "درود",
            "صبح بخیر",
            "عصر بخیر",
            "شب بخیر",
            "خسته نباشی",
            "hi",
            "hello"
        )
    }

    private fun isCapabilityQuestionWithoutDetails(s: String): Boolean {
        val asksCapability = s.contains("میتونی") || s.contains("می‌تونی") ||
            s.contains("میتوانی") || s.contains("می‌توانی") ||
            s.contains("کمکم کن") || s.contains("کمک کن")
        if (!asksCapability) return false
        return s.contains("هدف") || s.contains("کار") || s.contains("فعالیت") || s.contains("عادت")
    }

    private fun hasPlannerActionCue(s: String): Boolean {
        val cues = listOf(
            "هدف", "کار", "فعالیت", "عادت", "روتین", "برنامه", "تقسیم", "خرد کن",
            "خلاصه", "پیشرفت", "گزارش", "عملکرد", "انجام شده", "انجام نشده",
            "باقیمانده", "ناتمام", "زمان‌بندی", "بچین", "ثبت", "اضافه", "بساز",
            "حذف", "تیک", "تکمیل"
        )
        return cues.any { s.contains(it) }
    }

    private fun detectLocalIntentFallback(raw: String, lastAssistantText: String?): DetectedIntent {
        val s = PersianTextUtils.toEnglishDigits(raw.trim())
        if (isPureGreeting(s) || isCapabilityQuestionWithoutDetails(s)) {
            return DetectedIntent("CHAT", false, null)
        }
        if (!lastAssistantText.isNullOrBlank()) {
            when {
                lastAssistantText.contains("عنوان هدف") ->
                    return DetectedIntent("DATABASE_ACTION", true, "CREATE_GOAL")
                lastAssistantText.contains("عنوان کار یا فعالیت") ->
                    return DetectedIntent("DATABASE_ACTION", true, "CREATE_TASK")
                lastAssistantText.contains("نام عادت") ->
                    return DetectedIntent("DATABASE_ACTION", true, "CREATE_HABIT")
            }
        }
        return when {
            s.contains("خلاصه") || s.contains("پیشرفت") || s.contains("گزارش") || s.contains("عملکرد") ->
                DetectedIntent("DATABASE_ACTION", true, "QUERY_SUMMARY")
            s.contains("انجام نشده") || s.contains("باقیمانده") || s.contains("کارهای امروز") || s.contains("ناتمام") ->
                DetectedIntent("DATABASE_ACTION", true, "QUERY_UNFINISHED")
            s.contains("برنامه روزانه") || s.contains("پیشنهاد برنامه") || s.contains("برنامه امروز") ||
                s.contains("برنامه سبک") || s.contains("برنامه قابل انجام") || s.contains("برنامه این هفته") ||
                s.contains("زمان‌بندی") || s.contains("بچین") ->
                DetectedIntent("DATABASE_ACTION", true, "QUERY_SCHEDULE")
            s.contains("تقسیم") || s.contains("خرد کن") || s.contains("مراحل هدف") ->
                DetectedIntent("DATABASE_ACTION", true, "SPLIT_GOAL")
            s.startsWith("هدف") || s.contains("ساخت هدف") || s.contains("هدف جدید") || s.contains("ایجاد هدف") ->
                DetectedIntent("DATABASE_ACTION", true, "CREATE_GOAL")
            s.startsWith("عادت") || s.contains("ساخت عادت") || s.contains("عادت جدید") || s.contains("ایجاد عادت") ->
                DetectedIntent("DATABASE_ACTION", true, "CREATE_HABIT")
            s.startsWith("کار") || s.startsWith("فعالیت") || s.contains("افزودن کار") ||
                s.contains("اضافه کردن کار") || s.contains("فعالیت جدید") || s.contains("کار جدید") ||
                s.contains("ایجاد فعالیت") || s.contains("اضافه کن") ->
                DetectedIntent("DATABASE_ACTION", true, "CREATE_TASK")
            else -> DetectedIntent("CHAT", false, null)
        }
    }

    private suspend fun fallbackResponse(prompt: AssistantPromptInput): String {
        val tool = prompt.toolResult
        if (tool != null && tool.summaryText.isNotBlank()) {
            return tool.summaryText
        }
        val lastAiMsg = prompt.context.recentConversation.lastOrNull { !it.isFromUser }?.text
        if (offlineFallback != null) {
            return offlineFallback.generateOfflineReply(
                text = prompt.question,
                userName = prompt.context.userName,
                lastAssistantText = lastAiMsg
            ).first
        }
        val name = resolveDisplayName(prompt.context.userName)
        val hello = if (name != null) "سلام $name! \uD83C\uDF31" else "سلام! \uD83C\uDF31"
        return "$hello\nدر خدمتم. چطور می‌توانم امروز کمکت کنم؟"
    }

    private fun resolveDisplayName(userName: String?): String? {
        val clean = userName?.trim().orEmpty()
        if (clean.isBlank() || clean == "کاربر همراه تک1" || clean == "کاربر گرامی") {
            return null
        }
        return clean
    }
}
