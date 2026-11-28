package com.example.domain.assistant

import android.util.Log
import com.example.utilities.PersianTextUtils
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "GeminiAssistantModel"

class GeminiAssistantModel : AssistantModel {

    // Lazy structured intent classifier
    private val intentModel by lazy {
        val intentSchema = Schema.obj(
            properties = mapOf(
                "intentType" to Schema.string(
                    description = "High-level intent category: CHAT, QUESTION, PLANNING, or DATABASE_ACTION"
                ),
                "requiresTool" to Schema.boolean(
                    description = "True if the user asks to create, complete, delete, split a goal/task/habit/routine or explicitly inspect/summarize live planner data"
                ),
                "tool" to Schema.string(
                    description = "Tool name: CREATE_GOAL, CREATE_TASK, CREATE_HABIT, CREATE_ROUTINE, COMPLETE_TASK, DELETE_TASK, SPLIT_GOAL, QUERY_SUMMARY, QUERY_UNFINISHED, QUERY_SCHEDULE, or NONE",
                    nullable = true
                ),
                "title" to Schema.string(
                    description = "Extracted title of goal, task, habit, or routine",
                    nullable = true
                ),
                "daysFromNow" to Schema.integer(
                    description = "Offset in days from today (0 for today, 1 for tomorrow, 30 for a month)",
                    nullable = true
                ),
                "time" to Schema.string(
                    description = "Time in HH:MM 24-hour format",
                    nullable = true
                ),
                "priority" to Schema.integer(
                    description = "Priority 1 (low), 2 (medium), 3 (high)",
                    nullable = true
                ),
                "frequency" to Schema.string(
                    description = "Habit frequency: DAILY or WEEKLY",
                    nullable = true
                ),
                "goalId" to Schema.integer(
                    description = "Target goal ID if mentioned",
                    nullable = true
                ),
                "taskId" to Schema.integer(
                    description = "Target task ID if mentioned",
                    nullable = true
                ),
                "subtasks" to Schema.array(
                    items = Schema.string(),
                    description = "Subtasks if splitting a goal",
                    nullable = true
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
            modelName = "gemini-3.8-flash",
            generationConfig = config
        )
    }

    // Lazy conversational generator
    private val responseModel by lazy {
        val config = generationConfig {
            temperature = 0.6f
        }
        Firebase.ai.generativeModel(
            modelName = "gemini-3.8-flash",
            generationConfig = config
        )
    }

    override suspend fun detectIntent(userMessage: String): DetectedIntent {
        val trimmed = userMessage.trim()
        return try {
            withTimeout(20_000L) {
                val analysisPrompt = """
                    تحلیل نیت (Intent Detection) برای اپلیکیشن برنامه‌ریزی «همراه تک1»:
                    پیام کاربر: "$trimmed"

                    بررسی کن آیا کاربر درخواست اجرای یک ابزار روی پایگاه‌داده برنامه را دارد یا خیر:
                    ابزارهای موجود:
                    - CREATE_GOAL: ساخت هدف جدید
                    - CREATE_TASK: افزودن فعالیت یا کار روزانه
                    - CREATE_HABIT: ساخت عادت جدید (روزانه یا هفتگی)
                    - CREATE_ROUTINE: ساخت روتین جدید
                    - COMPLETE_TASK: تیک زدن یا انجام‌شدن یک کار
                    - DELETE_TASK: حذف یک کار
                    - SPLIT_GOAL: تقسیم هدف به چند کار کوچک (subtasks)
                    - QUERY_SUMMARY: گزارش یا خلاصه پیشرفت
                    - QUERY_UNFINISHED: فهرست کارهای انجام نشده
                    - QUERY_SCHEDULE: پیشنهاد زمان‌بندی روزانه
                    - NONE: اگر پیام سوال علمی/عمومی، احوالپرسی، راهنمایی، مشاوره یا گفتگو است و نیاز به ابزار ندارد.

                    اگر ابزار SPLIT_GOAL انتخاب شد، در فیلد subtasks چند مرحله عملی کوتاه و دقیق به فارسی پیشنهاد بده.
                    فقط بر اساس متن واقعی کاربر استخراج کن و چیزی حدس نزن.
                """.trimIndent()

                val response = intentModel.generateContent(analysisPrompt)
                val jsonStr = response.text ?: return@withTimeout detectLocalIntentFallback(trimmed)
                val json = JSONObject(jsonStr)
                val requiresTool = json.optBoolean("requiresTool", false)
                val tool = json.optString("tool", "NONE").takeIf { it.isNotBlank() && it.uppercase() != "NONE" }
                val intentType = json.optString("intentType", if (requiresTool) "DATABASE_ACTION" else "CHAT")

                DetectedIntent(
                    intentType = intentType,
                    requiresTool = requiresTool && tool != null,
                    tool = tool,
                    parametersJson = jsonStr
                )
            }
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "Intent detection timed out, using local intent fallback", e)
            detectLocalIntentFallback(trimmed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Intent detection failed, using local intent fallback: ${e.message}", e)
            detectLocalIntentFallback(trimmed)
        }
    }

    override suspend fun generate(prompt: AssistantPromptInput): String {
        val historyBlock = if (prompt.context.recentConversation.isEmpty()) {
            "گفتگوی قبلی وجود ندارد."
        } else {
            prompt.context.recentConversation.joinToString("\n") { msg ->
                val role = if (msg.isFromUser) "کاربر" else "TAK1 GPT"
                "$role: ${msg.text}"
            }
        }

        val toolBlock = prompt.toolResult?.let {
            """
            نتیجه اجرای ابزار در برنامه:
            - وضعیت اجرا: ${if (it.executed) "موفق" else "ناموفق یا نیازمند اطلاعات بیشتر"}
            - گزارش ابزار: ${it.summaryText}
            """.trimIndent()
        } ?: "هیچ ابزاری در این نوبت اجرا نشده است."

        val fullPrompt = """
            تو TAK1 GPT، دستیار هوش مصنوعی اپلیکیشن «همراه تک1» هستی.

            دستورالعمل اصلی:
            ${prompt.instructions}

            اطلاعات مرتبط از حافظه و پایگاه‌داده زنده برنامه:
            ${prompt.context.appSnapshotSummary}

            تاریخچه مکالمه اخیر:
            $historyBlock

            $toolBlock

            سوال یا پیام فعلی کاربر:
            ${prompt.question}
        """.trimIndent()

        return try {
            withTimeout(45_000L) {
                val response = responseModel.generateContent(fullPrompt)
                val text = response.text
                if (!text.isNullOrBlank()) {
                    text
                } else {
                    fallbackResponse(prompt)
                }
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Response generation timed out", e)
            fallbackResponse(prompt, timedOut = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Response generation failed: ${e.message}", e)
            fallbackResponse(prompt)
        }
    }

    override suspend fun validate(answer: String, prompt: AssistantPromptInput): String {
        var cleaned = answer.trim()

        // Strip accidental outer markdown fences if present
        if (cleaned.startsWith("```") && cleaned.endsWith("```")) {
            cleaned = cleaned
                .removePrefix("```markdown")
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
        }

        if (cleaned.isBlank()) {
            return fallbackResponse(prompt)
        }

        // Ensure grounding with tool execution result if a tool ran and response somehow omitted confirmation
        val tool = prompt.toolResult
        if (tool != null && !tool.executed && cleaned.contains("با موفقیت ثبت شد")) {
            return tool.summaryText
        }

        return cleaned
    }

    private fun detectLocalIntentFallback(raw: String): DetectedIntent {
        val s = PersianTextUtils.toEnglishDigits(raw.trim())
        return when {
            s.contains("خلاصه") || s.contains("پیشرفت") || s.contains("گزارش") ->
                DetectedIntent("DATABASE_ACTION", true, "QUERY_SUMMARY")
            s.contains("انجام نشده") || s.contains("باقیمانده") || s.contains("کارهای امروز") || s.contains("ناتمام") ->
                DetectedIntent("DATABASE_ACTION", true, "QUERY_UNFINISHED")
            s.contains("برنامه روزانه") || s.contains("پیشنهاد برنامه") || s.contains("برنامه امروز") || s.contains("زمان‌بندی") ->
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

    private fun fallbackResponse(prompt: AssistantPromptInput, timedOut: Boolean = false): String {
        val tool = prompt.toolResult
        if (tool != null && tool.summaryText.isNotBlank()) {
            return tool.summaryText
        }
        return if (timedOut) {
            "زمان پاسخ‌گویی مدل هوش مصنوعی به پایان رسید. لطفاً اتصال اینترنت خود را بررسی کرده و دوباره تلاش کنید."
        } else {
            "در حال حاضر امکان برقراری ارتباط با سرویس هوش مصنوعی ابری وجود ندارد. لطفاً وضعیت اینترنت خود را بررسی کنید و دوباره سوال خود را بپرسید."
        }
    }
}
