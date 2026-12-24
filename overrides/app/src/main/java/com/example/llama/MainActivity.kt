package com.example.llama

import android.os.Bundle
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.arm.aichat.AiChat
import com.arm.aichat.InferenceEngine
import com.google.android.material.floatingactionbutton.FloatingActionButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.util.UUID

class MainActivity : AppCompatActivity() {
    private lateinit var statusView: TextView
    private lateinit var messagesView: RecyclerView
    private lateinit var inputView: EditText
    private lateinit var sendButton: FloatingActionButton
    private lateinit var newChatButton: TextView
    private lateinit var attachButton: TextView
    private lateinit var settingsButton: TextView
    private lateinit var settingsPanel: View
    private lateinit var memoryView: TextView
    private val pickedFiles = mutableListOf<Uri>()
    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        pickedFiles.clear()
        pickedFiles.addAll(uris)
        val names = uris.map { uri -> queryDisplayName(uri) }
        Toast.makeText(this, if (names.isEmpty()) "Файлы не выбраны" else "Добавлено: ${names.joinToString()} ", Toast.LENGTH_LONG).show()
    }

    private val messages = mutableListOf<Message>()
    private val adapter = MessageAdapter(messages)
    private var engine: InferenceEngine? = null
    private var generationJob: Job? = null
    private var modelReady = false
    private val assistantBuffer = StringBuilder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        statusView = findViewById(R.id.gguf)
        messagesView = findViewById(R.id.messages)
        inputView = findViewById(R.id.user_input)
        sendButton = findViewById(R.id.fab)
        newChatButton = findViewById(R.id.new_chat)
        attachButton = findViewById(R.id.attach_button)
        settingsButton = findViewById(R.id.settings_button)
        settingsPanel = findViewById(R.id.settings_panel)
        memoryView = findViewById(R.id.memory_text)
        attachButton.setOnClickListener { filePicker.launch(arrayOf("image/*", "text/*", "application/pdf", "application/*")) }
        settingsButton.setOnClickListener { settingsPanel.visibility = if (settingsPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        findViewById<View>(R.id.close_settings).setOnClickListener { settingsPanel.visibility = View.GONE }
        refreshMemoryStatus()

        messagesView.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        messagesView.adapter = adapter
        restoreMessages()

        inputView.isEnabled = false
        sendButton.isEnabled = false
        sendButton.setOnClickListener {
            if (generationJob?.isActive == true) {
                generationJob?.cancel()
            } else {
                sendMessage()
            }
        }
        newChatButton.setOnClickListener { startNewChat() }

        loadBundledModel()
    }

    private fun loadBundledModel() {
        statusView.text = "Подготовка Werez AI…"
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val activeEngine = AiChat.getInferenceEngine(applicationContext)
                engine = activeEngine
                val initialState = activeEngine.state.first {
                    it is InferenceEngine.State.Initialized || it is InferenceEngine.State.Error
                }
                if (initialState is InferenceEngine.State.Error) throw initialState.exception

                val modelFile = File(File(filesDir, "models"), MODEL_FILE)
                modelFile.parentFile?.mkdirs()
                if (!modelFile.exists() || modelFile.length() < MIN_MODEL_BYTES) {
                    modelFile.delete()
                    val tempFile = File(modelFile.parentFile, "$MODEL_FILE.part")
                    tempFile.delete()
                    withContext(Dispatchers.Main) {
                        statusView.text = "Загрузка модели Qwen 2.5 7B… Нужно около 3,3 ГБ интернета и свободного места."
                        inputView.hint = "Сначала загрузите модель…"
                    }
                    val connection = (URL(MODEL_URL).openConnection() as java.net.HttpURLConnection).apply {
                        connectTimeout = 30000
                        readTimeout = 120000
                        instanceFollowRedirects = true
                        requestMethod = "GET"
                        setRequestProperty("User-Agent", "WerezAI-Android")
                    }
                    try {
                        connection.connect()
                        if (connection.responseCode !in 200..299) {
                            throw java.io.IOException("Сервер модели вернул HTTP ${connection.responseCode}")
                        }
                        val total = connection.contentLengthLong
                        var copied = 0L
                        var lastUiUpdate = 0L
                        connection.inputStream.buffered().use { input ->
                            FileOutputStream(tempFile).buffered().use { output ->
                                val buffer = ByteArray(1024 * 1024)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    output.write(buffer, 0, count)
                                    copied += count
                                    if (copied - lastUiUpdate >= 16L * 1024 * 1024) {
                                        lastUiUpdate = copied
                                        val mb = copied / (1024 * 1024)
                                        val totalMb = if (total > 0) total / (1024 * 1024) else 0
                                        runOnUiThread {
                                            statusView.text = if (totalMb > 0)
                                                "Загрузка модели: $mb из $totalMb МБ"
                                            else "Загружено: $mb МБ"
                                        }
                                    }
                                }
                            }
                        }
                        if (tempFile.length() < MIN_MODEL_BYTES) {
                            throw java.io.IOException("Файл модели получен не полностью (${tempFile.length()} байт)")
                        }
                        if (!tempFile.renameTo(modelFile)) {
                            tempFile.copyTo(modelFile, overwrite = true)
                            tempFile.delete()
                        }
                    } finally {
                        connection.disconnect()
                    }
                }

                withContext(Dispatchers.Main) {
                    statusView.text = "Загрузка нейросети в память телефона…"
                }
                activeEngine.loadModel(modelFile.absolutePath)
                activeEngine.setSystemPrompt(SYSTEM_PROMPT)
                withContext(Dispatchers.Main) {
                    modelReady = true
                    statusView.text = "Werez AI готова · работает локально"
                    inputView.isEnabled = true
                    inputView.hint = "Напишите сообщение…"
                    sendButton.isEnabled = true
                    sendButton.setImageResource(R.drawable.outline_send_24)
                    if (messages.isEmpty()) addMessage("Привет! Я Werez AI. Модель работает прямо на телефоне.", false)
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    statusView.text = "Не удалось запустить модель: ${error.message ?: "ошибка"}"
                    Toast.makeText(this@MainActivity, "Ошибка загрузки/запуска модели", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun sendMessage() {
        val text = inputView.text?.toString()?.trim().orEmpty()
        if ((text.isEmpty() && pickedFiles.isEmpty()) || !modelReady) return
        val attachmentContext = buildAttachmentContext()
        val prompt = listOf(text, attachmentContext).filter { it.isNotBlank() }.joinToString("\n\n")
        inputView.setText("")
        addMessage(if (pickedFiles.isEmpty()) text else text + "\n📎 " + pickedFiles.joinToString { queryDisplayName(it) }, true)
        pickedFiles.clear()
        assistantBuffer.clear()
        sendButton.isEnabled = true
        sendButton.contentDescription = "Остановить ответ"

        generationJob = lifecycleScope.launch(Dispatchers.Default) {
            try {
                val memoryContext = withContext(Dispatchers.Main) { buildMemoryContext() }
                engine?.setSystemPrompt(SYSTEM_PROMPT + memoryContext)
                engine?.sendUserPrompt(prompt, 512)?.collect { token -> assistantBuffer.append(token) }
                withContext(Dispatchers.Main) {
                    addMessage(assistantBuffer.toString().trim().ifEmpty { "Ответ не получен." }, false)
                    refreshMemoryStatus()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    addMessage("Ошибка генерации: ${error.message ?: "неизвестная ошибка"}", false)
                }
            } finally {
                withContext(Dispatchers.Main) {
                    sendButton.isEnabled = true
                    sendButton.contentDescription = "Отправить"
                    inputView.isEnabled = modelReady
                }
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        var name = uri.lastPathSegment ?: "вложение"
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) name = cursor.getString(0) ?: name
        }
        return name
    }

    private fun buildAttachmentContext(): String {
        if (pickedFiles.isEmpty()) return ""
        return pickedFiles.joinToString("\n") { uri ->
            val name = queryDisplayName(uri)
            val type = contentResolver.getType(uri).orEmpty()
            if (type.startsWith("text/") || type.contains("json") || type.contains("csv")) {
                val content = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText().take(20000) }.orEmpty()
                "Файл $name (содержимое):\n$content"
            } else if (type.startsWith("image/")) {
                "Прикреплено изображение $name. Текущая текстовая модель не умеет анализировать пиксели изображения; не делай выводов о его содержимом."
            } else {
                "Прикреплён файл $name ($type). Его содержимое не извлечено этой версией приложения."
            }
        }
    }

    private fun buildMemoryContext(): String {
        val recent = messages.takeLast(12).joinToString("\n") { (if (it.isUser) "Пользователь: " else "Werez AI: ") + it.content.take(700) }
        val saved = getSharedPreferences(PREFS, MODE_PRIVATE).getString(LONG_MEMORY, "").orEmpty()
        return "\n\nЛОКАЛЬНАЯ ПАМЯТЬ ИСТОРИИ (используй как контекст, не выдумывай факты):\n$saved\nПоследние сообщения:\n$recent"
    }

    private fun refreshMemoryStatus() {
        if (::memoryView.isInitialized) memoryView.text = "Память включена\\nИстория диалогов сохраняется на этом телефоне. В контекст добавляются последние 12 сообщений."
    }

    private fun addMessage(text: String, isUser: Boolean) {
        messages.add(Message(UUID.randomUUID().toString(), text, isUser))
        adapter.notifyItemInserted(messages.lastIndex)
        messagesView.scrollToPosition(messages.lastIndex)
        saveMessages()
    }

    private fun startNewChat() {
        val activeEngine = engine ?: return
        if (!modelReady || generationJob?.isActive == true) return
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                activeEngine.cleanUp()
                val modelFile = File(File(filesDir, "models"), MODEL_FILE)
                activeEngine.loadModel(modelFile.absolutePath)
                activeEngine.setSystemPrompt(SYSTEM_PROMPT)
                withContext(Dispatchers.Main) {
                    messages.clear()
                    adapter.notifyDataSetChanged()
                    saveMessages()
                    addMessage("Новый чат. Чем могу помочь?", false)
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Не удалось начать новый чат", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun saveMessages() {
        val array = JSONArray()
        messages.forEach { message ->
            array.put(JSONObject().put("id", message.id).put("content", message.content).put("user", message.isUser))
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(HISTORY, array.toString()).putString(LONG_MEMORY, messages.filter { it.isUser }.takeLast(30).joinToString("\\n") { it.content.take(300) }).apply()
    }

    private fun restoreMessages() {
        val raw = getSharedPreferences(PREFS, MODE_PRIVATE).getString(HISTORY, "[]") ?: "[]"
        try {
            val array = JSONArray(raw)
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                messages.add(
                    Message(
                        item.optString("id", UUID.randomUUID().toString()),
                        item.optString("content"),
                        item.optBoolean("user")
                    )
                )
            }
            adapter.notifyDataSetChanged()
        } catch (_: Exception) {
            messages.clear()
        }
    }

    override fun onDestroy() {
        generationJob?.cancel()
        engine?.destroy()
        super.onDestroy()
    }

    companion object {
        private const val MODEL_FILE = "Qwen2.5-7B-Instruct-abliterated-v2-Q2_K.gguf"
        private const val MODEL_URL = "https://huggingface.co/tensorblock/Qwen2.5-7B-Instruct-abliterated-v2-GGUF/resolve/main/Qwen2.5-7B-Instruct-abliterated-v2-Q2_K.gguf?download=true"
        private const val MIN_MODEL_BYTES = 2_500_000_000L
        private const val PREFS = "werez_ai_local"
        private const val HISTORY = "chat_history"
        private const val LONG_MEMORY = "long_memory"
        private const val SYSTEM_PROMPT =
            "Ты Werez AI — локальный русскоязычный ИИ-помощник. Отвечай ясно, полезно и по-русски. " +
            "Не утверждай, что выполняешь действия, если фактически их не выполнял."
    }
}
