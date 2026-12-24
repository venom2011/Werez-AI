package com.example.llama

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog

/**
 * Credential setup screens. Credentials are stored only in the encrypted Android Keystore vault.
 * Remote OAuth/API verification is intentionally not claimed until each provider flow is implemented.
 */
object AuthManager {
    fun connectTelegramBot(activity: Activity) {
        secretDialog(activity, "Telegram Bot API token", "Токен от @BotFather", "telegram_bot_token",
            "Создай бота через @BotFather. Токен будет сохранён в зашифрованном хранилище телефона.")
    }

    fun connectGitHub(activity: Activity) {
        secretDialog(activity, "GitHub Personal Access Token", "github_pat_…", "github_token",
            "Создай Fine-grained token с минимальными правами и доступом только к нужным репозиториям.")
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
            .setMessage("Получи API ID и API Hash на my.telegram.org/apps. Сохранение этих данных ещё не выполняет вход в личный аккаунт: для этого потребуется отдельная реализация MTProto с подтверждением номера, кода и 2FA.")
            .setView(box)
            .setPositiveButton("Сохранить") { _, _ ->
                if (id.text.isNotBlank() && hash.text.isNotBlank()) {
                    SecureVault.put(activity, "telegram_api_id", id.text.toString().trim())
                    SecureVault.put(activity, "telegram_api_hash", hash.text.toString().trim())
                    ActionJournal.record(activity, "telegram.personal.api_configured", "API credentials stored")
                    Toast.makeText(activity, "API-данные сохранены; аккаунт пока не подключён", Toast.LENGTH_LONG).show()
                }
            }
            .setNeutralButton("Удалить") { _, _ ->
                SecureVault.remove(activity, "telegram_api_id")
                SecureVault.remove(activity, "telegram_api_hash")
                SecureVault.remove(activity, "telegram_session")
            }
            .setNegativeButton("Отмена", null).show()
    }

    fun showGoogleSetupRequirements(activity: Activity) {
        AlertDialog.Builder(activity).setTitle("Google OAuth")
            .setMessage("Для входа нужен Android OAuth Client ID из Google Cloud Console, package name и SHA-1 сертификата подписи APK, а также включённые Gmail API и Drive API. OAuth-поток ещё не подключён; Client Secret нельзя встраивать в APK.")
            .setPositiveButton("Открыть Google Cloud") { _, _ ->
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://console.cloud.google.com/apis/credentials")))
                ActionJournal.record(activity, "google.oauth.setup_opened", "Google Cloud credentials")
            }.setNegativeButton("Закрыть", null).show()
    }

    private fun secretDialog(activity: Activity, title: String, hint: String, key: String, explanation: String) {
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
            .setPositiveButton("Сохранить") { _, _ ->
                val value = field.text.toString().trim()
                if (value.isNotEmpty()) {
                    SecureVault.put(activity, key, value)
                    ActionJournal.record(activity, "credential.saved", key, "encrypted")
                    Toast.makeText(activity, "Секрет сохранён зашифрованно", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("Отключить") { _, _ ->
                SecureVault.remove(activity, key)
                ActionJournal.record(activity, "credential.removed", key)
            }
            .setNegativeButton("Отмена", null).show()
    }
}
