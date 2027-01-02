package com.sohel.autoresponder

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

object TelegramApiClient {

    private val globalSendMutex = Mutex()
    @Volatile
    private var lastGlobalSendMs = 0L
    private val lastChatSendMs = ConcurrentHashMap<Long, Long>()

    /**
     * Calls any Telegram Bot API method with built-in FloodWait (429 retry_after) protection
     * and safe global/per-chat pacing.
     */
    suspend fun callApi(
        token: String,
        method: String,
        payload: JSONObject? = null,
        chatIdForRateLimit: Long = 0L,
        readTimeoutMs: Int = 20000,
        maxRetries: Int = 3
    ): JSONObject? = withContext(Dispatchers.IO) {
        if (token.isBlank()) return@withContext null

        val isSendingMethod = method in setOf(
            "sendMessage", "editMessageText", "deleteMessage", "answerCallbackQuery", "copyMessage"
        )

        var attempt = 0
        while (attempt <= maxRetries) {
            attempt++

            if (isSendingMethod) {
                paceSend(chatIdForRateLimit)
            }

            try {
                val url = URL("https://api.telegram.org/bot$token/$method")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = if (payload != null) "POST" else "GET"
                conn.connectTimeout = 15000
                conn.readTimeout = readTimeoutMs
                conn.doInput = true

                if (payload != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                        writer.write(payload.toString())
                        writer.flush()
                    }
                }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = if (stream != null) {
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
                } else {
                    ""
                }
                conn.disconnect()

                if (body.isBlank()) {
                    if (code in 500..599 && attempt <= maxRetries) {
                        delay(1500L * attempt)
                        continue
                    }
                    return@withContext null
                }

                val json = JSONObject(body)
                if (code == 429 || json.optInt("error_code", 0) == 429) {
                    val retryAfter = json.optJSONObject("parameters")?.optInt("retry_after", 5) ?: 5
                    val waitSec = retryAfter.coerceIn(1, 120)
                    delay((waitSec + 1) * 1000L)
                    continue
                }

                return@withContext json
            } catch (e: Exception) {
                if (method == "getUpdates") {
                    return@withContext null
                }
                if (attempt <= maxRetries) {
                    delay(1200L * attempt)
                } else {
                    return@withContext null
                }
            }
        }
        null
    }

    private suspend fun paceSend(chatId: Long) {
        globalSendMutex.withLock {
            val now = System.currentTimeMillis()
            // Keep safely below Telegram's 30 msg/sec global limit (~16-18 msg/sec max)
            val globalWait = (lastGlobalSendMs + 60L) - now
            if (globalWait > 0L) {
                delay(globalWait)
            }
            if (chatId != 0L) {
                val nowAfterGlobal = System.currentTimeMillis()
                val lastChat = lastChatSendMs[chatId] ?: 0L
                val chatWait = (lastChat + 1050L) - nowAfterGlobal
                if (chatWait > 0L) {
                    delay(chatWait)
                }
                lastChatSendMs[chatId] = System.currentTimeMillis()
            }
            lastGlobalSendMs = System.currentTimeMillis()
        }
    }

    suspend fun getMe(token: String): JSONObject? {
        return callApi(token, "getMe")
    }

    suspend fun getUpdates(token: String, offset: Long, timeoutSec: Int = 25): JSONArray? {
        val payload = JSONObject().apply {
            put("offset", offset)
            put("timeout", timeoutSec)
            put("allowed_updates", JSONArray(listOf("message", "callback_query", "chat_join_request")))
        }
        val res = callApi(
            token = token,
            method = "getUpdates",
            payload = payload,
            readTimeoutMs = (timeoutSec + 15) * 1000,
            maxRetries = 0
        ) ?: return null
        if (!res.optBoolean("ok", false)) return null
        return res.optJSONArray("result")
    }

    suspend fun sendMessage(
        token: String,
        chatId: Long,
        text: String,
        replyMarkup: JSONObject? = null,
        disablePreview: Boolean = true
    ): Long? {
        val payload = JSONObject().apply {
            put("chat_id", chatId)
            put("text", text)
            put("disable_web_page_preview", disablePreview)
            if (replyMarkup != null) put("reply_markup", replyMarkup)
        }
        val res = callApi(token, "sendMessage", payload, chatIdForRateLimit = chatId)
        if (res != null && res.optBoolean("ok", false)) {
            return res.optJSONObject("result")?.optLong("message_id", 0L)?.takeIf { it > 0L }
        }
        return null
    }

    suspend fun editMessageText(
        token: String,
        chatId: Long,
        messageId: Long,
        text: String,
        replyMarkup: JSONObject? = null,
        disablePreview: Boolean = true
    ): Boolean {
        val payload = JSONObject().apply {
            put("chat_id", chatId)
            put("message_id", messageId)
            put("text", text)
            put("disable_web_page_preview", disablePreview)
            if (replyMarkup != null) put("reply_markup", replyMarkup)
        }
        val res = callApi(token, "editMessageText", payload, chatIdForRateLimit = chatId)
        return res?.optBoolean("ok", false) == true
    }

    suspend fun deleteMessage(token: String, chatId: Long, messageId: Long): Boolean {
        val payload = JSONObject().apply {
            put("chat_id", chatId)
            put("message_id", messageId)
        }
        val res = callApi(token, "deleteMessage", payload, chatIdForRateLimit = chatId)
        return res?.optBoolean("ok", false) == true
    }

    suspend fun answerCallbackQuery(
        token: String,
        callbackQueryId: String,
        text: String = "",
        showAlert: Boolean = false
    ) {
        val payload = JSONObject().apply {
            put("callback_query_id", callbackQueryId)
            if (text.isNotBlank()) put("text", text)
            put("show_alert", showAlert)
        }
        callApi(token, "answerCallbackQuery", payload)
    }

    suspend fun isChatMember(token: String, channelId: String, userId: Long): Boolean {
        val payload = JSONObject().apply {
            put("chat_id", channelId.trim())
            put("user_id", userId)
        }
        val res = callApi(token, "getChatMember", payload) ?: return false
        if (!res.optBoolean("ok", false)) return false
        val status = res.optJSONObject("result")?.optString("status", "") ?: ""
        return status in setOf("creator", "administrator", "member", "restricted")
    }
}
