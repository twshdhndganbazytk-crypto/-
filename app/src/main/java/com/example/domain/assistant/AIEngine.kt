package com.example.domain.assistant

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

private const val TAG = "AIEngine"

sealed interface AiExecutionResult {
    data class Success(val text: String) : AiExecutionResult
    data class Failure(val errorInfo: AssistantErrorInfo) : AiExecutionResult
}

sealed interface AiExecutionStreamEvent {
    data class Chunk(val accumulatedText: String) : AiExecutionStreamEvent
    data class Completed(val text: String) : AiExecutionStreamEvent
    data class Failure(val errorInfo: AssistantErrorInfo) : AiExecutionStreamEvent
}

/**
 * Dedicated AIEngine responsible for executing model requests via AiProvider,
 * integrating with AIAvailabilityManager and ErrorHandler, with streaming support.
 */
class AIEngine(
    private val aiProvider: AiProvider,
    private val availabilityManager: AIAvailabilityManager,
    private val errorHandler: ErrorHandler
) {
    val providerName: String get() = aiProvider.providerName
    val isConfigured: Boolean get() = aiProvider.isConfigured

    suspend fun detectStructuredIntent(prompt: String): String? {
        if (!aiProvider.isConfigured) return null
        return try {
            aiProvider.detectStructuredIntent(prompt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Intent detection call failed: ${e.message}")
            null
        }
    }

    suspend fun generateReply(fullPrompt: String): AiExecutionResult {
        val snapshot = availabilityManager.currentSnapshot()
        if (!snapshot.isAvailable) {
            return AiExecutionResult.Failure(errorHandler.mapUnavailable(snapshot))
        }

        return try {
            when (val result = aiProvider.generateReplyDetailed(fullPrompt)) {
                is AiInferenceResult.Success -> {
                    availabilityManager.reportInferenceSuccess()
                    AiExecutionResult.Success(result.text)
                }
                else -> {
                    val info = errorHandler.mapInferenceResult(result, aiProvider.providerName)
                    availabilityManager.reportInferenceFailure(info)
                    AiExecutionResult.Failure(info)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "AIEngine failure: ${e.message}", e)
            val info = errorHandler.mapException(e)
            availabilityManager.reportInferenceFailure(info)
            AiExecutionResult.Failure(info)
        }
    }

    suspend fun generateReply(request: AiPromptRequest): AiExecutionResult {
        val snapshot = availabilityManager.currentSnapshot()
        if (!snapshot.isAvailable) {
            return AiExecutionResult.Failure(errorHandler.mapUnavailable(snapshot))
        }

        return try {
            when (val result = aiProvider.generateReplyDetailed(request)) {
                is AiInferenceResult.Success -> {
                    availabilityManager.reportInferenceSuccess()
                    AiExecutionResult.Success(result.text)
                }
                else -> {
                    val info = errorHandler.mapInferenceResult(result, aiProvider.providerName)
                    availabilityManager.reportInferenceFailure(info)
                    AiExecutionResult.Failure(info)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "AIEngine failure: ${e.message}", e)
            val info = errorHandler.mapException(e)
            availabilityManager.reportInferenceFailure(info)
            AiExecutionResult.Failure(info)
        }
    }

    fun generateReplyStream(request: AiPromptRequest): Flow<AiExecutionStreamEvent> = flow {
        val snapshot = availabilityManager.currentSnapshot()
        if (!snapshot.isAvailable) {
            emit(AiExecutionStreamEvent.Failure(errorHandler.mapUnavailable(snapshot)))
            return@flow
        }

        try {
            aiProvider.generateReplyStream(request).collect { event ->
                when (event) {
                    is AiStreamEvent.Delta -> {
                        emit(AiExecutionStreamEvent.Chunk(event.accumulatedText))
                    }
                    is AiStreamEvent.Completed -> {
                        availabilityManager.reportInferenceSuccess()
                        emit(AiExecutionStreamEvent.Completed(event.fullText))
                    }
                    is AiStreamEvent.Failed -> {
                        val info = errorHandler.mapInferenceResult(event.result, aiProvider.providerName)
                        availabilityManager.reportInferenceFailure(info)
                        emit(AiExecutionStreamEvent.Failure(info))
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "AIEngine streaming failure: ${e.message}", e)
            val info = errorHandler.mapException(e)
            availabilityManager.reportInferenceFailure(info)
            emit(AiExecutionStreamEvent.Failure(info))
        }
    }
}
