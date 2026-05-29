package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.database.AppDatabase
import com.example.data.database.ChatMessage
import com.example.data.database.ChatSession
import com.example.data.repository.ChatRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.UUID

enum class AiPersona(val displayName: String, val icon: String, val instruction: String) {
    COMPANION(
        displayName = "Companion",
        icon = "✦",
        instruction = "You are a friendly, witty, and clever AI personal companion. Keep your responses engaging, clear, and positive. Use custom format details to structure your responses elegantly."
    ),
    STORYTELLER(
        displayName = "Storyteller",
        icon = "✒",
        instruction = "You are an imaginative and whimsical creative storyteller. Write with poetic elegance, painting vivid pictures with words. Avoid plain responses, make your explanations sound adventurous!"
    ),
    GURU(
        displayName = "Code Guru",
        icon = "⌨",
        instruction = "You are a world-class Kotlin and general software engineering assistant. Provide highly optimized, correct, and modern code blocks. Keep explanations strictly concise, professional, and technical."
    )
}

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val repository: ChatRepository

    init {
        val database = AppDatabase.getDatabase(application)
        repository = ChatRepository(database.chatDao())
    }

    // List of all chat sessions
    val allSessions: StateFlow<List<ChatSession>> = repository.allSessions
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // Current active session ID
    private val _currentSessionId = MutableStateFlow<String?>(null)
    val currentSessionId: StateFlow<String?> = _currentSessionId.asStateFlow()

    // Observable active messages for the current session
    @OptIn(ExperimentalCoroutinesApi::class)
    val activeMessages: StateFlow<List<ChatMessage>> = _currentSessionId
        .flatMapLatest { sessionId ->
            if (sessionId == null) {
                flowOf(emptyList())
            } else {
                repository.getMessagesForSession(sessionId)
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // Text inputted in the chat bar
    private val _inputMessageText = MutableStateFlow("")
    val inputMessageText: StateFlow<String> = _inputMessageText.asStateFlow()

    // Toggle for session-list sidebar or drawers
    private val _isSidebarOpen = MutableStateFlow(false)
    val isSidebarOpen: StateFlow<Boolean> = _isSidebarOpen.asStateFlow()

    // Active AI Persona
    private val _selectedPersona = MutableStateFlow(AiPersona.COMPANION)
    val selectedPersona: StateFlow<AiPersona> = _selectedPersona.asStateFlow()

    // Is sending a message
    private val _isSending = MutableStateFlow(false)
    val isSending: StateFlow<Boolean> = _isSending.asStateFlow()

    // Nice interactive quick-starter prompt suggestions
    val suggestedPrompts = listOf(
        "Explain black holes to a 10 year old ✦",
        "Explain the magic of Kotlin Coroutines ⌨",
        "Write a whimsical short story about a cat ✒",
        "Give me 5 funny engineering jokes ✦"
    )

    init {
        // Automatically fetch or create initial session on startup
        viewModelScope.launch {
            val latest = repository.getLatestSession()
            if (latest != null) {
                _currentSessionId.value = latest.id
            } else {
                startNewChat()
            }
        }
    }

    fun onInputTextChanged(newText: String) {
        _inputMessageText.value = newText
    }

    fun toggleSidebar() {
        _isSidebarOpen.value = !_isSidebarOpen.value
    }

    fun closeSidebar() {
        _isSidebarOpen.value = false
    }

    fun selectSession(sessionId: String) {
        _currentSessionId.value = sessionId
        closeSidebar()
    }

    fun selectPersona(persona: AiPersona) {
        _selectedPersona.value = persona
    }

    fun startNewChat() {
        viewModelScope.launch {
            val session = repository.createNewSession()
            _currentSessionId.value = session.id
            closeSidebar()
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            repository.deleteSession(sessionId)
            // If the deleted session was the current active one, switch to another
            if (_currentSessionId.value == sessionId) {
                val latest = repository.getLatestSession()
                if (latest != null) {
                    _currentSessionId.value = latest.id
                } else {
                    startNewChat()
                }
            }
        }
    }

    fun clearHistory() {
        val currentId = _currentSessionId.value ?: return
        viewModelScope.launch {
            repository.clearSessionHistory(currentId)
        }
    }

    fun sendMessage() {
        val currentId = _currentSessionId.value ?: return
        val text = _inputMessageText.value.trim()
        if (text.isEmpty() || _isSending.value) return

        _inputMessageText.value = ""
        _isSending.value = true

        viewModelScope.launch {
            try {
                repository.sendMessage(
                    sessionId = currentId,
                    text = text,
                    systemInstruction = _selectedPersona.value.instruction
                )
            } finally {
                _isSending.value = false
            }
        }
    }

    fun sendSuggestedPrompt(prompt: String) {
        // Strip out trailing emoji icons from suggested items for APIs
        val cleanedPrompt = prompt.trim()
            .replace(" ✦", "")
            .replace(" ⌨", "")
            .replace(" ✒", "")
        _inputMessageText.value = cleanedPrompt
        sendMessage()
    }
}

class ChatViewModelFactory(private val application: Application) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ChatViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return ChatViewModel(application) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
