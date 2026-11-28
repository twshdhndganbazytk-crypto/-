package com.example.domain.assistant

import android.util.Log
import com.example.data.preferences.AssistantPersonality
import kotlinx.coroutines.CancellationException

private const val TAG = "ResponseGenerator"

class ResponseGenerator(
    private val aiProvider: AiProvider = FirebaseAiProvider()
) {

    suspend fun generate(
        prompt: AssistantPromptInput,
        isServiceAvailable: Boolean
    ): ResponseGenerationOutcome {
        val displayName = resolveDisplayName(prompt.context.userName)
        val tool = prompt.toolResult

        // Deterministic local domain engine result when offline or when external AI provider is unconfigured:
        // preserve factual truth and apply personality framing cleanly without inventing data.
        if (!isServiceAvailable || !aiProvider.isConfigured) {
            if (tool != null && tool.summaryText.isNotBlank()) {
                val styled = applyDeterministicPersonalityTone(
                    coreSummary = tool.summaryText,
                    personality = prompt.personality,
                    hasPendingConfirmation = tool.pendingConfirmationType != null
                )
                return ResponseGenerationOutcome(
                    text = styled,
                    isRemoteSuccess = false,
                    isError = false
                )
            }
            if (!aiProvider.isConfigured) {
                return ResponseGenerationOutcome(
                    text = if (prompt.detectedLanguage == "en") {
                        "External AI provider (${aiProvider.providerName}) is not configured in this environment. Deterministic planner operations (tasks, goals, habits, reviews, and local memory) remain fully operational."
                    } else {
                        "ارائه‌دهنده هوش مصنوعی (${aiProvider.providerName}) در این محیط پیکربندی نشده است؛ اما بخش‌های اجرایی دستیار (ثبت وظایف، مرور صبحگاهی و شبانه، گزارش هفتگی، اهداف، عادت‌ها و حافظه محلی) به‌صورت کامل فعال و قابل استفاده هستند."
                    },
                    isRemoteSuccess = false,
                    isError = true,
                    errorReason = "AI_PROVIDER_NOT_CONFIGURED"
                )
            }
            return ResponseGenerationOutcome(
                text = if (prompt.detectedLanguage == "en") {
                    "The AI service is currently unavailable because there is no internet connection. Please check your connection and try again."
                } else {
                    "سرویس هوش مصنوعی در حال حاضر در دسترس نیست (اتصال اینترنت برقرار نیست). لطفاً پس از برقراری اتصال دوباره تلاش کنید."
                },
                isRemoteSuccess = false,
                isError = true,
                errorReason = "SERVICE_UNAVAILABLE"
            )
        }

        val fullPrompt = buildSystemPrompt(prompt, displayName)

        try {
            val raw = aiProvider.generateReply(fullPrompt)
            val text = validate(raw.orEmpty(), prompt)
            if (text.isNotBlank()) {
                return ResponseGenerationOutcome(text = text, isRemoteSuccess = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "AI provider failed: ${e.message}", e)
        }

        // Honest fallback: return verified local tool summary if one executed, else report error honestly
        return if (tool != null && tool.summaryText.isNotBlank()) {
            ResponseGenerationOutcome(
                text = applyDeterministicPersonalityTone(
                    coreSummary = tool.summaryText,
                    personality = prompt.personality,
                    hasPendingConfirmation = tool.pendingConfirmationType != null
                ),
                isRemoteSuccess = false,
                isError = false
            )
        } else {
            ResponseGenerationOutcome(
                text = if (prompt.detectedLanguage == "en") {
                    "Could not reach the AI service right now. Please try again."
                } else {
                    "در حال حاضر امکان دریافت پاسخ از سرویس هوش مصنوعی وجود ندارد. لطفاً دوباره تلاش کنید."
                },
                isRemoteSuccess = false,
                isError = true,
                errorReason = "AI_UNREACHABLE"
            )
        }
    }

    fun applyDeterministicPersonalityTone(
        coreSummary: String,
        personality: AssistantPersonality,
        hasPendingConfirmation: Boolean = false
    ): String {
        val body = coreSummary.trim()
        if (hasPendingConfirmation) {
            // Preserve unambiguous confirmation wording at the end, add light tone header only if appropriate
            return when (personality) {
                AssistantPersonality.CONCISE -> body
                AssistantPersonality.BOLD -> "⚡ تصمیم‌گیری سریع:\n$body"
                AssistantPersonality.POETIC -> "✨ در امتداد مسیر امروز:\n$body"
                AssistantPersonality.HUMOROUS -> "😄 یک لحظه هماهنگی قبل از اجرا:\n$body"
                AssistantPersonality.MOTIVATIONAL -> "🌱 یک قدم هوشمندانه جلوتر:\n$body"
            }
        }
        return when (personality) {
            AssistantPersonality.CONCISE ->
                body.lineSequence().filter { it.isNotBlank() }.joinToString("\n")
            AssistantPersonality.MOTIVATIONAL ->
                "$body\n\n💪 عالی پیش می‌روی؛ همین قدم‌های پیوسته نتیجه را می‌سازند."
            AssistantPersonality.POETIC ->
                "✨ هر گام کوچک، سطر تازه‌ای در دفتر روزهای روشن توست.\n\n$body"
            AssistantPersonality.HUMOROUS ->
                "$body\n\n😄 اگر کارها هم به همین مرتبی خودشون انجام می‌شدن که عالی بود؛ ولی من کنارتم!"
            AssistantPersonality.BOLD ->
                "⚡ روشن و بی‌پرده:\n$body\n\n🎯 الان وقت به تعویق انداختن نیست؛ اولین قدم را همین حالا بردار."
        }
    }

    fun validate(rawAnswer: String, prompt: AssistantPromptInput): String {
        var cleaned = rawAnswer.trim()
        if (cleaned.startsWith("```") && cleaned.endsWith("```")) {
            cleaned = cleaned
                .removePrefix("```markdown")
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
        }
        cleaned = cleaned
            .removePrefix("دستیار:")
            .removePrefix("Assistant:")
            .trim()

        val tool = prompt.toolResult
        if (tool != null && !tool.executed && cleaned.contains("با موفقیت ثبت شد")) {
            return tool.summaryText
        }
        if (tool?.pendingConfirmationType != null) {
            return tool.summaryText
        }
        return cleaned
    }

    private fun buildSystemPrompt(
        prompt: AssistantPromptInput,
        displayName: String?
    ): String {
        val historyBlock = if (prompt.context.recentConversation.isEmpty()) {
            "گفتگوی قبلی در این نشست وجود ندارد."
        } else {
            prompt.context.recentConversation.joinToString("\n") { msg ->
                val role = if (msg.isFromUser) "کاربر" else "دستیار"
                "$role: ${msg.text}"
            }
        }

        val toolBlock = prompt.toolResult?.let {
            """
            نتیجه واقعی موتورهای اجرایی روی پایگاه‌داده:
            - وضعیت اجرا: ${if (it.executed) "انجام و در پایگاه‌داده تأیید شد" else "انجام نشد / نیازمند اطلاعات یا تأیید کاربر"}
            - گزارش دقیق موتور: ${it.summaryText}
            """.trimIndent()
        } ?: "هیچ عملیات پایگاه‌داده‌ای در این نوبت اجرا نشده است."

        val langInstruction = if (prompt.detectedLanguage == "en") {
            "Respond naturally in clear, helpful English matching the user's language."
        } else {
            "به فارسی کاملاً طبیعی، دقیق، غیرتکراری و کاربردی پاسخ بده."
        }

        return """
            تو دستیار هوشمند حرفه‌ای اپلیکیشن برنامه‌ریزی «همراه تک1» هستی.
            شخصیت فعال انتخاب‌شده توسط کاربر: **${prompt.personality.persianLabel} (${prompt.personality.englishLabel})**
            دستورالعمل لحن شخصیت: ${prompt.personality.toneInstruction}

            قوانین اصلی تو:
            1. $langInstruction
            2. صداقت و دقت مطلق: اگر عملیات در پایگاه‌داده اجرا نشده (executed=false)، هرگز نگو ثبت یا حذف شد. هیچ عدد، آمار، یا وضعیت تکمیل جعلی نساز و صرفاً داده‌های واقعی snapshot و گزارش ابزار را بازتاب بده. تغییر لحن شخصیت هرگز نباید دقت اعداد، تاریخ‌ها و حقایق را تغییر دهد.
            3. ادامه پیوسته گفتگو: به تاریخچه مکالمه اخیر و حافظه بلندمدت کاربر توجه کن.
            4. اگر کاربر صرفاً سلام کرد، کوتاه و گرم مطابق لحن شخصیت و با نام (${displayName ?: "دوست عزیز"}) احوالپرسی کن.
            5. اگر نتیجه ابزار واقعی موجود است، پاسخ را کاملاً منطبق با داده واقعی ابزار و با لحن شخصیت فعال بنویس.
            6. به تمام سؤالات عمومی، علمی، برنامه‌نویسی و مشاوره‌ای نیز دقیق پاسخ بده.

            دستورالعمل تکمیلی:
            ${prompt.instructions}

            وضعیت واقعی برنامه و حافظه کاربر:
            ${prompt.context.appSnapshotSummary}

            تاریخچه مکالمه اخیر:
            $historyBlock

            $toolBlock

            پیام فعلی کاربر:
            ${prompt.question}
        """.trimIndent()
    }

    private fun resolveDisplayName(userName: String?): String? {
        val clean = userName?.trim().orEmpty()
        if (clean.isBlank() || clean == "کاربر همراه تک1" || clean == "کاربر گرامی") {
            return null
        }
        return clean
    }
}

typealias ResponseGenerationEngine = ResponseGenerator
