package com.example.data.repository

import android.util.Log
import com.example.BuildConfig
import com.example.data.*
import com.example.data.database.ChatDao
import com.example.data.database.ChatMessage
import com.example.data.database.ChatSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import java.util.UUID

class ChatRepository(private val chatDao: ChatDao) {

    val allSessions: Flow<List<ChatSession>> = chatDao.getAllSessions()

    fun getMessagesForSession(sessionId: String): Flow<List<ChatMessage>> {
        return chatDao.getMessagesForSession(sessionId)
    }

    suspend fun getLatestSession(): ChatSession? {
        return chatDao.getLatestSession()
    }

    suspend fun getSessionById(sessionId: String): ChatSession? {
        return chatDao.getSessionById(sessionId)
    }

    suspend fun createNewSession(): ChatSession {
        val id = UUID.randomUUID().toString()
        val session = ChatSession(
            id = id,
            title = "New Chat",
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis()
        )
        chatDao.insertSession(session)
        return session
    }

    suspend fun deleteSession(sessionId: String) {
        chatDao.deleteSessionById(sessionId)
    }

    suspend fun clearSessionHistory(sessionId: String) {
        chatDao.deleteMessagesForSession(sessionId)
        val s = chatDao.getSessionById(sessionId)
        if (s != null) {
            chatDao.updateSession(s.copy(title = "New Chat", updatedAt = System.currentTimeMillis()))
        }
    }

    suspend fun sendMessage(sessionId: String, text: String, systemInstruction: String? = null) {
        if (text.isBlank()) return

        // 1. Check if session exists, create if not
        var session = chatDao.getSessionById(sessionId)
        if (session == null) {
            session = ChatSession(
                id = sessionId,
                title = "New Chat",
                createdAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis()
            )
            chatDao.insertSession(session)
        }

        // 2. Generate title if this is the very first message
        val currentCount = chatDao.getMessageCount(sessionId)
        if (currentCount == 0) {
            val titleText = if (text.length > 25) text.substring(0, 22) + "..." else text
            chatDao.updateSession(session.copy(title = titleText, updatedAt = System.currentTimeMillis()))
        } else {
            chatDao.updateSession(session.copy(updatedAt = System.currentTimeMillis()))
        }

        // 3. Save the user's message
        val userMsg = ChatMessage(
            sessionId = sessionId,
            sender = "USER",
            text = text,
            timestamp = System.currentTimeMillis()
        )
        chatDao.insertMessage(userMsg)

        // 4. Save a pending Model message (for loading feedback)
        val pendingMsg = ChatMessage(
            sessionId = sessionId,
            sender = "MODEL",
            text = "",
            timestamp = System.currentTimeMillis() + 10,
            isPending = true
        )
        val pendingId = chatDao.insertMessage(pendingMsg)

        // 5. Gather history for Gemini
        // We read the existing messages flow value once
        val historyList = chatDao.getMessagesForSession(sessionId).firstOrNull() ?: emptyList()
        
        // Map to Gemini Format
        // Exclude pending message, exclude errors, exclude currently typed message (it will be added as last/new user content)
        val apiContents = historyList
            .filter { !it.isPending && !it.isError }
            .map {
                val role = if (it.sender == "USER") "user" else "model"
                Content(role = role, parts = listOf(Part(text = it.text)))
            }
            // Append the last user message we just created as the active turn if not already appended
            .toMutableList().apply {
                if (none { it.role == "user" && it.parts.firstOrNull()?.text == text }) {
                    add(Content(role = "user", parts = listOf(Part(text = text))))
                }
            }

        // 6. Make network request and update DB status
        try {
            val apiKey = BuildConfig.GEMINI_API_KEY
            if (apiKey.isBlank().or(apiKey == "MY_GEMINI_API_KEY")) {
                throw Exception("Your Gemini API Key is missing. Please add it to the Secrets panel in AI Studio.")
            }

            val sysInst = systemInstruction?.let {
                Content(role = "system", parts = listOf(Part(text = it)))
            }

            val request = GenerateContentRequest(
                contents = apiContents,
                systemInstruction = sysInst
            )

            val apiResponse = RetrofitClient.service.generateContent(apiKey, request)
            val modelResponseText = apiResponse.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text
                ?: "I apologize, but I did not receive a response from the service. Please try again."

            // Update pending message with the generated text
            chatDao.updateMessage(
                ChatMessage(
                    id = pendingId,
                    sessionId = sessionId,
                    sender = "MODEL",
                    text = modelResponseText,
                    timestamp = System.currentTimeMillis(),
                    isPending = false
                )
            )

        } catch (e: Exception) {
            Log.e("ChatRepository", "Error generating response", e)
            val errorText = when {
                e.message?.contains("API Key") == true -> e.message ?: "API Key missing."
                e.message?.contains("timeout") == true -> "Connection timed out. The model took too long to respond. Please check your connection and retry."
                else -> "Failed to connect to AI server. Error: ${e.message}"
            }
            chatDao.updateMessage(
                ChatMessage(
                    id = pendingId,
                    sessionId = sessionId,
                    sender = "MODEL",
                    text = errorText,
                    timestamp = System.currentTimeMillis(),
                    isPending = false,
                    isError = true
                )
            )
        }
    }
}
