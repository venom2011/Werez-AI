package com.example.llama

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Provider credential setup.
 * Tokens are stored only after the provider confirms them.
 * Personal Telegram MTProto and Google OAuth require separate client configuration.
 */
object AuthManager {
    fun connectTelegramBot(activity: Activity) {
        secretDialog(
            activity,
            "Вход в Telegram-бота",
            "Токен от @BotFather",
            "telegram_bot_token",
            "Токен будет проверен через официальный Telegram Bot API и сохранён только при успешной проверке."
        ) { token ->
            val connection = (URL("https://api.telegram.org/bot" + token + "/getMe").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15000
                readTimeout = 15000
            }
            try {
                val code = connection.responseCode
                val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                val json = JSONObject(body)
                if (code == 200 && json.optBoolean("ok")) {
                    val bot = json.optJSONObject("result")
                    val username = bot?.optString("username").orEmpty()
                    Verification(true, if (username.isNotBlank()) "Бот @$username успешно подключён" else "Telegram-бот успешно проверен")
                } else {
                    Verification(false, "Telegram отклонил токен (HTTP $code). Проверь токен у @BotFather.")
                }
            } finally {
                connection.disconnect()
            }
        }
    }

    fun connectGitHub(activity: Activity) {
        secretDialog(
            activity,
            "Вход в GitHub",
            "github_pat_…",
            "github_token",
            "Токен будет проверен через GitHub API. Используй Fine-grained token с минимальными правами и доступом только к нужным репозиториям."
        ) { token ->
            val connection = (URL("https://api.github.com/user").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer " + token)
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                connectTimeout = 15000
                readTimeout = 15000
            }
            try {
                val code = connection.responseCode
                val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                val json = JSONObject(body)
                val login = json.optString("login")
                if (code == 200 && login.isNotBlank()) {
                    Verification(true, "GitHub успешно подключён: @$login")
                } else {
                    Verification(false, "GitHub не принял токен (HTTP $code). Проверь срок действия и права токена.")
                }
            } finally {
                connection.disconnect()
            }
        }
    }

    fun configureTelegramPersonal(activity: Activity) {
        val id = EditText(activity).apply {
            hint = "API ID"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(SecureVault.get(activity, "telegram_api_id").orEmpty())
        }
        val hash = EditText(activity).apply {
            hint = "API Hash"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(SecureVault.get(activity, "telegram_api_hash").orEmpty())
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 8, 48, 0)
            addView(id)
            addView(hash)
        }
        AlertDialog.Builder(activity).setTitle("Личный Telegram")
            .setMessage("API ID и API Hash можно получить на my.telegram.org/apps. Сейчас здесь сохраняются только API-данные. Полноценный вход в личный аккаунт с кодом подтверждения и 2FA ещё не реализован (нужен MTProto-клиент).")
            .setView(box)
            .setPositiveButton("Сохранить настройки") { _, _ ->
                val apiId = id.text.toString().trim()
                val apiHash = hash.text.toString().trim()
                if (apiId.isNotBlank() && apiHash.isNotBlank() && apiId.all { it.isDigit() }) {
                    SecureVault.put(activity, "telegram_api_id", apiId)
                    SecureVault.put(activity, "telegram_api_hash", apiHash)
                    ActionJournal.record(activity, "telegram.personal.api_configured", "API credentials stored")
                    Toast.makeText(activity, "Настройки сохранены; личный аккаунт ещё не авторизован", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(activity, "Проверь API ID и API Hash", Toast.LENGTH_LONG).show()
                }
            }
            .setNeutralButton("Удалить") { _, _ ->
                SecureVault.remove(activity, "telegram_api_id")
                SecureVault.remove(activity, "telegram_api_hash")
                SecureVault.remove(activity, "telegram_session")
                ActionJournal.record(activity, "telegram.personal.credentials_removed", "API credentials removed")
            }
            .setNegativeButton("Отмена", null).show()
    }

    fun showGoogleSetupRequirements(activity: Activity) {
        AlertDialog.Builder(activity).setTitle("Google / Gmail / Drive")
            .setMessage("Вход Google OAuth пока не реализован. Для него нужны Android OAuth Client ID, package name, SHA-1 сертификата подписи APK и включённые Gmail API и Drive API. Client Secret нельзя встраивать в APK. Сейчас кнопка не сохраняет пароль и не имитирует подключение.")
            .setPositiveButton("Открыть Google Cloud") { _, _ ->
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://console.cloud.google.com/apis/credentials")))
                ActionJournal.record(activity, "google.oauth.setup_opened", "Google Cloud credentials")
            }.setNegativeButton("Закрыть", null).show()
    }

    private data class Verification(val ok: Boolean, val message: String)

    private fun secretDialog(
        activity: Activity,
        title: String,
        hint: String,
        key: String,
        explanation: String,
        verify: (String) -> Verification
    ) {
        val field = EditText(activity).apply {
            this.hint = hint
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setText(SecureVault.get(activity, key).orEmpty())
        }
        AlertDialog.Builder(activity).setTitle(title).setMessage(explanation)
            .setView(LinearLayout(activity).apply {
                setPadding(48, 8, 48, 0)
                addView(field)
            })
            .setPositiveButton("Проверить и войти") { _, _ ->
                val value = field.text.toString().trim()
                if (value.isBlank()) {
                    Toast.makeText(activity, "Введи токен", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Toast.makeText(activity, "Проверяем подключение…", Toast.LENGTH_SHORT).show()
                Thread {
                    val result = try { verify(value) } catch (_: Exception) {
                        Verification(false, "Не удалось связаться с сервисом. Проверь интернет и попробуй ещё раз.")
                    }
                    activity.runOnUiThread {
                        if (result.ok) {
                            SecureVault.put(activity, key, value)
                            ActionJournal.record(activity, "account.connected", key, "verified")
                        } else {
                            ActionJournal.record(activity, "account.connection_failed", key, "rejected")
                        }
                        Toast.makeText(activity, result.message, Toast.LENGTH_LONG).show()
                    }
                }.start()
            }
            .setNeutralButton("Отключить") { _, _ ->
                SecureVault.remove(activity, key)
                ActionJournal.record(activity, "account.disconnected", key)
                Toast.makeText(activity, "Подключение удалено", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Отмена", null).show()
    }
}
