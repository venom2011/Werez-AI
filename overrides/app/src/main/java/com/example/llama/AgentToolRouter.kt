package com.example.llama

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Strict allow-list tool router for model-proposed actions.
 * Model output is untrusted data: it can never supply an arbitrary URL, shell command, or HTTP method.
 */
data class AgentToolCall(val name: String, val arguments: JSONObject)

object AgentToolRouter {
    private const val MAX_RESPONSE_CHARS = 100_000

    fun parse(modelOutput: String): AgentToolCall? {
        val raw = modelOutput.trim()
            .removePrefix("```json").removePrefix("```")
            .removeSuffix("```").trim()
        return runCatching {
            // Require the whole response to be a tool-call JSON object; never execute JSON quoted in prose.
            val root = JSONObject(raw)
            val call = root.optJSONObject("tool_call") ?: return null
            val name = call.optString("name")
            val args = call.optJSONObject("arguments") ?: return null
            if (name !in ALLOWED_TOOLS) return null
            AgentToolCall(name, args)
        }.getOrNull()
    }

    fun requiresConfirmation(call: AgentToolCall): Boolean =
        call.name in setOf("telegram.bot.sendMessage", "telegram.bot.setMyCommands", "github.createIssue")

    fun description(call: AgentToolCall): String = when (call.name) {
        "telegram.bot.getMe" -> "Проверить подключённого Telegram-бота"
        "telegram.bot.getUpdates" -> "Получить последние обновления Telegram-бота"
        "telegram.bot.getWebhookInfo" -> "Проверить настройки webhook Telegram-бота"
        "telegram.bot.getMyCommands" -> "Посмотреть команды Telegram-бота"
        "telegram.bot.setMyCommands" -> "Изменить список команд Telegram-бота"
        "telegram.bot.sendMessage" -> "Отправить сообщение от имени Telegram-бота"
        "github.getUser" -> "Посмотреть подключённый GitHub-аккаунт"
        "github.listRepos" -> "Получить список доступных репозиториев GitHub"
        "github.createIssue" -> "Создать issue в GitHub"
        else -> "Неизвестное действие"
    }

    fun preview(call: AgentToolCall): String = when (call.name) {
        "telegram.bot.sendMessage" ->
            "Чат: ${call.arguments.optString("chat_id")}\n\nСообщение:\n${call.arguments.optString("text").take(3000)}"
        "github.createIssue" ->
            "Репозиторий: ${call.arguments.optString("repo")}\nЗаголовок: ${call.arguments.optString("title")}\n\n${call.arguments.optString("body").take(2000)}"
        else -> description(call)
    }

    fun execute(context: Context, call: AgentToolCall): String {
        return when (call.name) {
            "telegram.bot.getMe" -> telegram(context, "getMe", JSONObject(), "GET")
            "telegram.bot.getUpdates" -> telegram(context, "getUpdates", JSONObject(), "GET")
            "telegram.bot.getWebhookInfo" -> telegram(context, "getWebhookInfo", JSONObject(), "GET")
            "telegram.bot.getMyCommands" -> telegram(context, "getMyCommands", JSONObject(), "GET")
            "telegram.bot.setMyCommands" -> {
                val commands = call.arguments.optJSONArray("commands")
                    ?: throw IllegalArgumentException("Нужен массив commands.")
                require(commands.length() in 1..100) { "Можно задать от 1 до 100 команд." }
                for (i in 0 until commands.length()) {
                    val item = commands.optJSONObject(i) ?: throw IllegalArgumentException("Команда должна быть объектом.")
                    val command = item.optString("command")
                    val description = item.optString("description")
                    require(command.matches(Regex("[a-z0-9_]{1,32}"))) { "Неверное имя команды: $command" }
                    require(description.isNotBlank() && description.length <= 256) { "Описание команды должно содержать 1–256 символов." }
                }
                telegram(context, "setMyCommands", JSONObject().put("commands", commands), "POST")
            }
            "telegram.bot.sendMessage" -> {
                val chatId = call.arguments.optString("chat_id").trim()
                val message = call.arguments.optString("text").trim()
                require(chatId.isNotBlank()) { "Не указан chat_id." }
                require(message.isNotBlank() && message.length <= 4096) { "Текст сообщения должен содержать 1–4096 символов." }
                telegram(context, "sendMessage", JSONObject().put("chat_id", chatId).put("text", message), "POST")
            }
            "github.getUser" -> github(context, "GET", "/user", null)
            "github.listRepos" -> github(context, "GET", "/user/repos?per_page=20&sort=updated", null)
            "github.createIssue" -> {
                val repo = call.arguments.optString("repo").trim()
                val title = call.arguments.optString("title").trim()
                val body = call.arguments.optString("body").trim()
                require(repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) { "Неверный формат repo. Нужен owner/name." }
                require(title.isNotBlank() && title.length <= 256) { "Заголовок issue обязателен (до 256 символов)." }
                github(context, "POST", "/repos/$repo/issues", JSONObject().put("title", title).put("body", body))
            }
            else -> throw IllegalArgumentException("Инструмент не разрешён.")
        }
    }

    private fun telegram(context: Context, method: String, body: JSONObject, httpMethod: String): String {
        val token = SecureVault.get(context, "telegram_bot_token")
            ?: throw IllegalStateException("Сначала подключи Telegram-бота в настройках.")
        val query = if (method == "getUpdates") "?limit=10&timeout=0" else ""
        val url = URL("https://api.telegram.org/bot$token/$method$query")
        return request(url, httpMethod, body, null)
    }

    private fun github(context: Context, method: String, path: String, body: JSONObject?): String {
        val token = SecureVault.get(context, "github_token")
            ?: throw IllegalStateException("Сначала подключи GitHub в настройках.")
        return request(URL("https://api.github.com$path"), method, body ?: JSONObject(), token)
    }

    private fun request(url: URL, method: String, body: JSONObject, bearer: String?): String {
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 25_000
            setRequestProperty("Accept", "application/json")
            if (bearer != null) {
                setRequestProperty("Authorization", "Bearer $bearer")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            }
            if (method == "POST") {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (method == "POST") {
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader()?.use { it.readText().take(MAX_RESPONSE_CHARS) }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("Сервис вернул HTTP $code: ${safeError(response)}")
            return compactResponse(response)
        } finally {
            connection.disconnect()
        }
    }

    private fun safeError(raw: String): String = runCatching {
        val json = JSONObject(raw)
        json.optString("description").ifBlank { json.optString("message") }.take(240)
    }.getOrDefault("запрос отклонён")

    private fun compactResponse(raw: String): String = runCatching {
        val json = JSONObject(raw)
        when {
            json.has("result") && json.opt("result") is JSONArray ->
                JSONObject().put("ok", json.optBoolean("ok")).put("result", json.optJSONArray("result")).toString()
            json.has("result") -> JSONObject().put("ok", json.optBoolean("ok")).put("result", json.opt("result")).toString()
            else -> json.toString()
        }.take(12_000)
    }.getOrDefault(raw.take(12_000))

    private val ALLOWED_TOOLS = setOf(
        "telegram.bot.getMe",
        "telegram.bot.getUpdates",
        "telegram.bot.getWebhookInfo",
        "telegram.bot.getMyCommands",
        "telegram.bot.setMyCommands",
        "telegram.bot.sendMessage",
        "github.getUser",
        "github.listRepos",
        "github.createIssue"
    )
}
