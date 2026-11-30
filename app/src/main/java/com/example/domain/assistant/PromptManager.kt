package com.example.domain.assistant

/**
 * Dedicated PromptManager responsible for assembling structured, role-anchored,
 * memory-aware prompts for Firebase AI Logic (`systemInstruction` + `user`/`model` turns + context).
 */
class PromptManager {

    fun buildPromptRequest(
        prompt: AssistantPromptInput,
        displayName: String?
    ): AiPromptRequest {
        val context = prompt.context
        val effectiveUserName = context.conversationFacts["user_name"] ?: displayName
        val isEnglish = prompt.detectedLanguage == "en"

        val factsLines = buildList {
            effectiveUserName?.let {
                add(if (isEnglish) "- User name in this chat: $it" else "- نام کاربر در این گفتگو: $it")
            }
            context.conversationFacts.entries
                .filter { it.key != "user_name" }
                .forEach { (k, v) ->
                    val label = when (k) {
                        "user_role" -> if (isEnglish) "User role/profession" else "حرفه/نقش کاربر"
                        else -> k
                    }
                    add("- $label: $v")
                }
            context.conversationNotes.forEach { note ->
                add(if (isEnglish) "- Mentioned preference/note: $note" else "- نکته و ترجیح گفته‌شده در گفتگو: $note")
            }
        }

        val recentIds = context.recentConversation.map { it.id }.toSet()
        val combinedHistory = (
            context.relevantPastMessages.filter { it.id !in recentIds } +
                context.recentConversation
            )
            .filter { !it.isError && it.text.isNotBlank() }
            .distinctBy { it.id }
            .sortedWith(compareBy<com.example.data.local.entity.AssistantMessageEntity> { it.timestamp }.thenBy { it.id })

        val turns = combinedHistory.map { msg ->
            PromptTurn(isFromUser = msg.isFromUser, text = msg.text.trim())
        }

        val contextParts = mutableListOf<String>()
        if (isEnglish) {
            contextParts.add("Response language: Clear, natural English matching the user's message.")
            contextParts.add("Active personality (${prompt.personality.englishLabel}): ${prompt.personality.toneInstructionFor("en")}")
        } else {
            contextParts.add("زبان پاسخ: فارسی طبیعی، روان، معیار و دقیق.")
            contextParts.add("شخصیت فعال (${prompt.personality.persianLabel}): ${prompt.personality.toneInstructionFor("fa")}")
        }

        if (factsLines.isNotEmpty()) {
            contextParts.add(
                (if (isEnglish) "Conversation facts & preferences:\n" else "اطلاعات و نکات اختصاصی همین گفتگو:\n") +
                    factsLines.joinToString("\n")
            )
        }

        if (context.activeTopic.isNotBlank()) {
            contextParts.add(
                if (isEnglish) "Active topic: ${context.activeTopic}"
                else "موضوع فعال گفتگو: ${context.activeTopic}"
            )
        }

        if (context.conversationSummary.isNotBlank()) {
            contextParts.add(
                if (isEnglish) "Summary of earlier turns:\n${context.conversationSummary}"
                else "خلاصه پیام‌های پیشین این گفتگو:\n${context.conversationSummary}"
            )
        }

        if (prompt.toolResult != null) {
            val res = prompt.toolResult
            contextParts.add(
                if (isEnglish) {
                    """
                    Verified planner engine result:
                    - Executed in database: ${res.executed}
                    - Engine report: ${res.summaryText}
                    """.trimIndent()
                } else {
                    """
                    نتیجه واقعی موتورهای برنامه‌ریزی روی پایگاه‌داده:
                    - وضعیت اجرا: ${if (res.executed) "انجام و در پایگاه‌داده تأیید شد" else "در پایگاه‌داده تغییری ثبت نشد (پیشنهادی یا نیازمند تأیید کاربر)"}
                    - گزارش دقیق موتور: ${res.summaryText}
                    """.trimIndent()
                }
            )
        }

        contextParts.add(
            if (isEnglish) {
                "Today (${context.todayJalali}) — Live planner snapshot:\n${context.appSnapshotSummary}"
            } else {
                "وضعیت زنده برنامه و حافظه بلندمدت کاربر:\n${context.appSnapshotSummary}"
            }
        )

        if (prompt.instructions.isNotBlank()) {
            contextParts.add(prompt.instructions.trim())
        }

        return AiPromptRequest(
            systemInstruction = FirebaseAiProvider.CANONICAL_PERSIAN_SYSTEM_INSTRUCTION,
            turns = turns,
            contextBlock = contextParts.joinToString("\n\n"),
            currentUserMessage = prompt.question,
            detectedLanguage = prompt.detectedLanguage,
            legacyFlatPrompt = buildConversationPrompt(prompt, displayName)
        )
    }

    fun buildConversationPrompt(
        prompt: AssistantPromptInput,
        displayName: String?
    ): String {
        val context = prompt.context
        val effectiveUserName = context.conversationFacts["user_name"] ?: displayName

        val factsBlock = buildList {
            context.conversationFacts.entries.forEach { (k, v) ->
                val label = when (k) {
                    "user_name" -> "نام کاربر در این گفتگو"
                    "user_role" -> "حرفه/نقش کاربر"
                    else -> k
                }
                add("- $label: $v")
            }
            context.conversationNotes.forEach { note ->
                add("- نکته و ترجیح کاربر: $note")
            }
        }.let { lines ->
            if (lines.isEmpty()) "نکته فردی ثبت‌شده در این گفتگو وجود ندارد." else lines.joinToString("\n")
        }

        val summaryBlock = context.conversationSummary.takeIf { it.isNotBlank() }
            ?: "هنوز خلاصه بلندمدت برای این گفتگو تولید نشده است."

        val recentIds = context.recentConversation.map { it.id }.toSet()
        val relevantOlder = context.relevantPastMessages.filter { it.id !in recentIds }
        val relevantOlderBlock = if (relevantOlder.isEmpty()) {
            "پیام قدیمی مرتبطی انتخاب نشده است."
        } else {
            relevantOlder.joinToString("\n") { msg ->
                val role = if (msg.isFromUser) "کاربر" else "دستیار"
                "$role: ${msg.text}"
            }
        }

        val historyBlock = if (context.recentConversation.isEmpty()) {
            "گفتگوی قبلی در این نشست وجود ندارد."
        } else {
            context.recentConversation.joinToString("\n") { msg ->
                val role = if (msg.isFromUser) "کاربر" else "دستیار"
                "$role: ${msg.text}"
            }
        }

        val toolBlock = prompt.toolResult?.let {
            """
            نتیجه واقعی موتورهای اجرایی روی پایگاه‌داده:
            - وضعیت اجرا: ${if (it.executed) "انجام و در پایگاه‌داده تأیید شد" else "انجام نشد / پیشنهادی یا نیازمند اطلاعات/تأیید کاربر"}
            - گزارش دقیق موتور: ${it.summaryText}
            """.trimIndent()
        } ?: "هیچ عملیات پایگاه‌داده‌ای در این نوبت اجرا نشده است."

        val toneText = prompt.personality.toneInstructionFor(prompt.detectedLanguage)
        val langInstruction = if (prompt.detectedLanguage == "en") {
            "Respond naturally in clear, helpful English matching the user's language."
        } else {
            "به فارسی کاملاً طبیعی، روان، معیار، غیرتکراری و کاربردی پاسخ بده (بدون ترکیب بی‌دلیل انگلیسی)."
        }

        return """
            ${FirebaseAiProvider.CANONICAL_PERSIAN_SYSTEM_INSTRUCTION}

            شناسه گفتگوی ایزوله: ${context.sessionId}
            شخصیت فعال: ${prompt.personality.persianLabel}
            دستورالعمل لحن شخصیت: $toneText
            جهت‌دهی زبانی: $langInstruction
            نام کاربر: ${effectiveUserName ?: "دوست عزیز"}
            ${prompt.instructions.takeIf { it.isNotBlank() }?.let { "نکته تکمیلی: $it" } ?: ""}

            حافظه اختصاصی همین گفتگو (ایزوله برای گفتگو #${context.sessionId}):
            $factsBlock
            موضوع فعال: ${context.activeTopic.ifBlank { "عمومی / برنامه‌ریزی" }}
            خلاصه زمینه مکالمات قبلی این گفتگو:
            $summaryBlock

            پیام‌های قدیمی مرتبط در همین گفتگو:
            $relevantOlderBlock

            تاریخچه مکالمه اخیر همین گفتگو:
            $historyBlock

            وضعیت واقعی برنامه و حافظه بلندمدت کاربر:
            ${context.appSnapshotSummary}

            $toolBlock

            پیام فعلی کاربر:
            ${prompt.question}
        """.trimIndent()
    }
}
