package com.example.llama

import android.os.Bundle
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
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
    private lateinit var previewScroll: View
    private lateinit var previewItems: LinearLayout
    private val pickedFiles = mutableListOf<Uri>()
    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        pickedFiles.clear()
        pickedFiles.addAll(uris)
        updateAttachmentPreviews()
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
        previewScroll = findViewById(R.id.attachments_preview)
        previewItems = findViewById(R.id.attachments_preview_items)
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
                        statusView.text = "Подготовка встроенной модели из APK…"
                        inputView.hint = "Подготовка модели…"
                    }
                    assets.open(MODEL_ASSET).buffered().use { input ->
                        FileOutputStream(tempFile).buffered().use { output ->
                            input.copyTo(output, 1024 * 1024)
                        }
                    }
                    if (tempFile.length() < MIN_MODEL_BYTES) {
                        tempFile.delete()
                        throw java.io.IOException("Встроенная модель повреждена или отсутствует")
                    }
                    if (!tempFile.renameTo(modelFile)) {
                        tempFile.copyTo(modelFile, overwrite = true)
                        tempFile.delete()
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
        updateAttachmentPreviews()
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

    private fun updateAttachmentPreviews() {
        if (!::previewItems.isInitialized) return
        previewItems.removeAllViews()
        previewScroll.visibility = if (pickedFiles.isEmpty()) View.GONE else View.VISIBLE
        pickedFiles.toList().forEachIndexed { index, uri ->
            val isImage = contentResolver.getType(uri).orEmpty().startsWith("image/")
            val chip = if (isImage) {
                ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(68), dp(68)).also {
                        it.marginEnd = dp(8)
                    }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        intArrayOf(Color.argb(210, 26, 91, 170), Color.argb(210, 150, 25, 55))
                    ).apply {
                        cornerRadius = dp(14).toFloat()
                        setStroke(dp(1), Color.argb(190, 235, 244, 255))
                    }
                    clipToOutline = true
                    setImageURI(uri)
                    contentDescription = "Изображение ${queryDisplayName(uri)}. Нажмите, чтобы убрать."
                }
            } else {
                TextView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52)).also {
                        it.marginEnd = dp(8)
                    }
                    gravity = Gravity.CENTER
                    setPadding(dp(13), 0, dp(13), 0)
                    text = "📄 " + queryDisplayName(uri).take(18)
                    setTextColor(Color.WHITE)
                    textSize = 12f
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        intArrayOf(Color.argb(210, 24, 78, 140), Color.argb(210, 120, 25, 48))
                    ).apply {
                        cornerRadius = dp(14).toFloat()
                        setStroke(dp(1), Color.argb(170, 235, 244, 255))
                    }
                }
            }
            chip.setOnClickListener {
                if (index in pickedFiles.indices) {
                    pickedFiles.removeAt(index)
                    updateAttachmentPreviews()
                }
            }
            previewItems.addView(chip)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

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
                "Прикреплено изображение $name. В этой сборке визуальный анализ ещё не подключён; не утверждай, что видел его содержимое."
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
        private const val MODEL_ASSET = "models/Qwen2.5-7B-Instruct-abliterated-v2-Q2_K.gguf"
        private const val MIN_MODEL_BYTES = 2_500_000_000L
        private const val PREFS = "werez_ai_local"
        private const val HISTORY = "chat_history"
        private const val LONG_MEMORY = "long_memory"
        private const val SYSTEM_PROMPT =
            "Ты Werez AI — локальный русскоязычный ИИ-помощник. Отвечай ясно, полезно и по-русски. " +
            "Не утверждай, что выполняешь действия, если фактически их не выполнял."
    }
}
