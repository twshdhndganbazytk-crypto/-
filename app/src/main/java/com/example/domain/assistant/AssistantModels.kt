package com.example.domain.assistant

import com.example.data.local.entity.AssistantMessageEntity

data class DetectedIntent(
    val intentType: String,
    val requiresTool: Boolean,
    val tool: String? = null,
    val parametersJson: String? = null
)

data class MemoryContext(
    val userName: String?,
    val todayJalali: String,
    val recentConversation: List<AssistantMessageEntity>,
    val appSnapshotSummary: String
)

data class ToolExecutionResult(
    val executed: Boolean,
    val actionTag: String?,
    val summaryText: String
)

data class AssistantPromptInput(
    val question: String,
    val context: MemoryContext,
    val toolResult: ToolExecutionResult?,
    val instructions: String
)

interface AssistantModel {
    suspend fun detectIntent(userMessage: String): DetectedIntent
    suspend fun generate(prompt: AssistantPromptInput): String
    suspend fun validate(answer: String, prompt: AssistantPromptInput): String
}

interface AssistantMemory {
    suspend fun recordUserMessageIfPending(userMessage: String)
    suspend fun retrieve(userMessage: String, userName: String? = null): MemoryContext
    suspend fun save(userMessage: String, answer: String, actionTag: String? = null): AssistantMessageEntity
}

interface AssistantTools {
    suspend fun execute(tool: String?, userMessage: String, parametersJson: String? = null): ToolExecutionResult?
}
