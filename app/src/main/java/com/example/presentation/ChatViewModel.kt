package com.example.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.PlanYarApplication
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.preferences.AssistantPersonality
import com.example.data.repository.PlannerRepository
import com.example.domain.assistant.ConversationEngine
import com.example.utilities.ServiceAvailabilityProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val repository: PlannerRepository,
    private val conversationEngine: ConversationEngine,
    private val availabilityProvider: ServiceAvailabilityProvider
) : ViewModel() {

    private val activeSessionId = MutableStateFlow(1L)
    private val pageLimit = MutableStateFlow(20)
    private val _isThinking = MutableStateFlow(false)
    private val _errorMessage = MutableStateFlow<String?>(null)

    val isThinking: StateFlow<Boolean> = _isThinking.asStateFlow()
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()
    val isServiceAvailable: StateFlow<Boolean> = availabilityProvider.isAvailable

    val messages: StateFlow<List<AssistantMessageEntity>> = combine(activeSessionId, pageLimit) { sId, limit ->
        sId to limit
    }.flatMapLatest { (sId, limit) ->
        repository.observeSessionMessagesWindow(sId, limit)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    fun sendMessage(
        userText: String,
        userName: String? = null,
        personality: AssistantPersonality = AssistantPersonality.MOTIVATIONAL
    ) {
        val trimmed = userText.trim()
        if (trimmed.isBlank()) return
        availabilityProvider.refresh()
        viewModelScope.launch {
            _isThinking.value = true
            _errorMessage.value = null
            try {
                val reply = conversationEngine.processMessage(
                    userMessage = trimmed,
                    userName = userName,
                    sessionId = activeSessionId.value,
                    personality = personality,
                    idempotencyKey = UUID.randomUUID().toString()
                )
                if (reply.isError) {
                    _errorMessage.value = reply.text
                }
            } finally {
                _isThinking.value = false
            }
        }
    }

    fun startNewSession() {
        viewModelScope.launch {
            val newId = conversationEngine.memoryManager.createNewSession()
            activeSessionId.value = newId
            pageLimit.value = 20
        }
    }

    fun loadMoreMessages() {
        pageLimit.value += 20
    }

    fun clearHistory() {
        viewModelScope.launch {
            repository.clearSessionMessages(activeSessionId.value)
        }
    }

    companion object {
        fun factory(app: PlanYarApplication): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return ChatViewModel(
                        repository = app.repository,
                        conversationEngine = app.conversationEngine,
                        availabilityProvider = app.networkMonitor
                    ) as T
                }
            }
    }
}
