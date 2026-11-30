package com.example.domain.assistant

import com.example.data.preferences.AssistantPersonality
import kotlinx.coroutines.CancellationException

class ResponseGenerator(
    private val aiProvider: AiProvider = FirebaseAiProvider(),
    private val promptManager: PromptManager = PromptManager(),
    private val errorHandler: ErrorHandler = ErrorHandler(),
    private val aiEngine: AIEngine? = null
) {

    suspend fun generate(
        prompt: AssistantPromptInput,
        isServiceAvailable: Boolean
    ): ResponseGenerationOutcome = generateStreaming(
        prompt = prompt,
        isServiceAvailable = isServiceAvailable,
        onChunk = {}
    )

    suspend fun generateStreaming(
        prompt: AssistantPromptInput,
        isServiceAvailable: Boolean,
        onChunk: suspend (String) -> Unit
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
                val err = errorHandler.mapInferenceResult(
                    AiInferenceResult.NotConfigured,
                    aiProvider.providerName
                )
                return ResponseGenerationOutcome(
                    text = if (prompt.detectedLanguage == "en") err.englishMessage else err.persianMessage,
                    isRemoteSuccess = false,
                    isError = true,
                    errorReason = err.code.name
                )
            }
            val err = errorHandler.mapUnavailable(
                AiAvailabilitySnapshot(AiAvailabilityStatus.OFFLINE, isAvailable = false)
            )
            return ResponseGenerationOutcome(
                text = if (prompt.detectedLanguage == "en") err.englishMessage else err.persianMessage,
                isRemoteSuccess = false,
                isError = true,
                errorReason = err.code.name
            )
        }

        // If a confirmation prompt is waiting for user approval, keep deterministic clarity immediately
        if (tool?.pendingConfirmationType != null && tool.summaryText.isNotBlank()) {
            return ResponseGenerationOutcome(
                text = applyDeterministicPersonalityTone(
                    coreSummary = tool.summaryText,
                    personality = prompt.personality,
                    hasPendingConfirmation = true
                ),
                isRemoteSuccess = false,
                isError = false
            )
        }

        val request = promptManager.buildPromptRequest(prompt, displayName)

        try {
            var completedText: String? = null
            var failureInfo: AssistantErrorInfo? = null

            val eventFlow = if (aiEngine != null) {
                aiEngine.generateReplyStream(request)
            } else {
                kotlinx.coroutines.flow.flow {
                    aiProvider.generateReplyStream(request).collect { ev ->
                        when (ev) {
                            is AiStreamEvent.Delta -> emit(AiExecutionStreamEvent.Chunk(ev.accumulatedText))
                            is AiStreamEvent.Completed -> emit(AiExecutionStreamEvent.Completed(ev.fullText))
                            is AiStreamEvent.Failed -> emit(
                                AiExecutionStreamEvent.Failure(
                                    errorHandler.mapInferenceResult(ev.result, aiProvider.providerName)
                                )
                            )
                        }
                    }
                }
            }

            eventFlow.collect { event ->
                when (event) {
                    is AiExecutionStreamEvent.Chunk -> {
                        val preview = sanitizeStreamPreview(event.accumulatedText)
                        if (preview.isNotBlank()) {
                            onChunk(preview)
                        }
                    }
                    is AiExecutionStreamEvent.Completed -> {
                        completedText = event.text
                    }
                    is AiExecutionStreamEvent.Failure -> {
                        failureInfo = event.errorInfo
                    }
                }
            }

            completedText?.let { raw ->
                val validated = validate(raw, prompt)
                if (validated.isNotBlank()) {
                    return ResponseGenerationOutcome(text = validated, isRemoteSuccess = true)
                }
            }

            failureInfo?.let { errInfo ->
                if (tool != null && tool.summaryText.isNotBlank()) {
                    return ResponseGenerationOutcome(
                        text = applyDeterministicPersonalityTone(
                            coreSummary = tool.summaryText,
                            personality = prompt.personality,
                            hasPendingConfirmation = tool.pendingConfirmationType != null
                        ),
                        isRemoteSuccess = false,
                        isError = false
                    )
                }
                return ResponseGenerationOutcome(
                    text = if (prompt.detectedLanguage == "en") {
                        errInfo.englishMessage
                    } else {
                        errInfo.persianMessage
                    },
                    isRemoteSuccess = false,
                    isError = true,
                    errorReason = errInfo.code.name
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val info = errorHandler.mapException(e)
            if (tool == null || tool.summaryText.isBlank()) {
                return ResponseGenerationOutcome(
                    text = if (prompt.detectedLanguage == "en") info.englishMessage else info.persianMessage,
                    isRemoteSuccess = false,
                    isError = true,
                    errorReason = info.code.name
                )
            }
        }

        // Honest fallback: return verified local tool summary if one exists, else report empty/error honestly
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
            val err = errorHandler.mapInferenceResult(AiInferenceResult.EmptyResponse, aiProvider.providerName)
            ResponseGenerationOutcome(
                text = if (prompt.detectedLanguage == "en") err.englishMessage else err.persianMessage,
                isRemoteSuccess = false,
                isError = true,
                errorReason = err.code.name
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
        var cleaned = stripLeadingRoleTags(rawAnswer.trim())
        if (cleaned.startsWith("```") && cleaned.endsWith("```")) {
            val firstNewline = cleaned.indexOf('\n')
            val withoutOpen = if (firstNewline in 3..18) {
                cleaned.substring(firstNewline + 1)
            } else {
                cleaned.removePrefix("```")
            }
            cleaned = withoutOpen.removeSuffix("```").trim()
        }
        cleaned = stripLeadingRoleTags(cleaned)

        val tool = prompt.toolResult
        if (tool != null && !tool.executed && cleaned.contains("با موفقیت ثبت شد")) {
            return tool.summaryText
        }
        if (tool?.pendingConfirmationType != null) {
            return tool.summaryText
        }

        // Guard against returning verbatim echo of the user's question as the assistant answer
        val normalizedQuestion = prompt.question.trim().trimEnd('!', '؟', '?', '.', ' ')
        val normalizedAnswer = cleaned.trimEnd('!', '؟', '?', '.', ' ')
        if (normalizedQuestion.length >= 3 && normalizedAnswer == normalizedQuestion && tool == null) {
            return ""
        }

        // Prevent exact verbatim repetition of immediately preceding assistant reply
        val lastAssistantReply = prompt.context.recentConversation
            .lastOrNull { !it.isFromUser && !it.isError }
            ?.text
            ?.trim()
        if (!lastAssistantReply.isNullOrBlank() && cleaned == lastAssistantReply && tool == null) {
            cleaned = if (prompt.detectedLanguage == "en") {
                "$cleaned\n\nLet me know if you'd like to explore a specific detail further."
            } else {
                "$cleaned\n\nاگر بخواهی می‌توانم همین موضوع را دقیق‌تر یا با زاویه دیگری بررسی کنم."
            }
        }
        return cleaned
    }

    private fun sanitizeStreamPreview(accumulated: String): String {
        return stripLeadingRoleTags(accumulated)
    }

    private fun stripLeadingRoleTags(text: String): String {
        var result = text.trimStart()
        val prefixes = listOf("دستیار:", "Assistant:", "assistant:", "model:", "همراه تک1:", "TAK1 GPT:")
        var changed = true
        while (changed) {
            changed = false
            for (prefix in prefixes) {
                if (result.startsWith(prefix)) {
                    result = result.removePrefix(prefix).trimStart()
                    changed = true
                }
            }
        }
        return result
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
