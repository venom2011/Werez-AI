package com.example.llama

import android.os.Bundle
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.widget.EditText
import android.text.InputType
import androidx.appcompat.app.AlertDialog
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
import com.arm.aichat.internal.VisionBridge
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
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

class MainActivity : AppCompatActivity() {
    private lateinit var statusView: TextView
    private lateinit var messagesView: RecyclerView
    private lateinit var inputView: EditText
    private lateinit var sendButton: FloatingActionButton
    private lateinit var newChatButton: TextView
    private lateinit var chatListButton: TextView
    private lateinit var chatListPanel: View
    private lateinit var chatListItems: LinearLayout
    private var activeChatId: String = ""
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
    private var multimodalProjector: File? = null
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
        chatListButton = findViewById(R.id.chat_list_button)
        chatListPanel = findViewById(R.id.chat_list_panel)
        chatListItems = findViewById(R.id.chat_list_items)
        attachButton = findViewById(R.id.attach_button)
        settingsButton = findViewById(R.id.settings_button)
        settingsPanel = findViewById(R.id.settings_panel)
        memoryView = findViewById(R.id.memory_text)
        previewScroll = findViewById(R.id.attachments_preview)
        previewItems = findViewById(R.id.attachments_preview_items)
        attachButton.setOnClickListener { filePicker.launch(arrayOf("image/*", "text/*", "application/pdf", "application/*")) }
        settingsButton.setOnClickListener { settingsPanel.visibility = if (settingsPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        findViewById<View>(R.id.close_settings).setOnClickListener { settingsPanel.visibility = View.GONE }
        findViewById<View>(R.id.close_chat_list).setOnClickListener { chatListPanel.visibility = View.GONE }
        findViewById<View>(R.id.telegram_setup).setOnClickListener { AuthManager.connectTelegramBot(this) }
        findViewById<View>(R.id.telegram_personal_setup).setOnClickListener { AuthManager.configureTelegramPersonal(this) }
        findViewById<View>(R.id.github_setup).setOnClickListener { AuthManager.connectGitHub(this) }
        findViewById<View>(R.id.google_setup).setOnClickListener { AuthManager.showGoogleSetupRequirements(this) }
        findViewById<View>(R.id.files_setup).setOnClickListener {
            filePicker.launch(arrayOf("*/*"))
            ActionJournal.record(this, "android.files.picker", "Opened system file picker")
        }
        findViewById<View>(R.id.browser_setup).setOnClickListener { showBrowserDialog() }
        findViewById<View>(R.id.android_setup).setOnClickListener {
            startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
            ActionJournal.record(this, "android.settings.opened", "System settings")
        }
        findViewById<View>(R.id.computer_setup).setOnClickListener {
            AlertDialog.Builder(this).setTitle("Управление компьютером")
                .setMessage("Для безопасного управления ПК понадобится отдельный клиент Werez AI на компьютере и сопряжение по одноразовому коду. Клиент ещё не реализован.")
                .setPositiveButton("Понятно", null).show()
        }
        findViewById<View>(R.id.journal_setup).setOnClickListener { showActionJournal() }
        findViewById<View>(R.id.agent_setup).setOnClickListener { toggleAgentMode() }
        findViewById<View>(R.id.memory_setup).setOnClickListener { toggleLongMemory() }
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
        chatListButton.setOnClickListener { toggleChatList() }

        loadBundledModel()
    }

    private fun showSecretDialog(title: String, message: String, key: String) {
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "Секретное значение"
            setText(SecureVault.get(this@MainActivity, key).orEmpty())
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), 0)
            addView(field)
        }
        AlertDialog.Builder(this).setTitle(title).setMessage(message).setView(container)
            .setPositiveButton("Сохранить") { _, _ ->
                val value = field.text.toString().trim()
                if (value.isNotEmpty()) {
                    SecureVault.put(this, key, value)
                    ActionJournal.record(this, "credential.saved", key, "encrypted")
                    Toast.makeText(this, "Секрет сохранён в Android Keystore", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("Удалить") { _, _ ->
                SecureVault.remove(this, key)
                ActionJournal.record(this, "credential.removed", key)
            }
            .setNegativeButton("Отмена", null).show()
    }

    private fun showBrowserDialog() {
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "https://example.com"
        }
        AlertDialog.Builder(this).setTitle("Открыть сайт").setView(field)
            .setPositiveButton("Открыть") { _, _ ->
                var value = field.text.toString().trim()
                if (value.isNotEmpty()) {
                    if (!value.startsWith("https://") && !value.startsWith("http://")) value = "https://$value"
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(value))) }
                        .onFailure { Toast.makeText(this, "Не удалось открыть ссылку", Toast.LENGTH_SHORT).show() }
                    ActionJournal.record(this, "browser.open", value.take(120))
                }
            }.setNegativeButton("Отмена", null).show()
    }

    private fun showActionJournal() {
        val entries = ActionJournal.read(this).take(60)
        AlertDialog.Builder(this).setTitle("Журнал действий")
            .setMessage(if (entries.isEmpty()) "Записей пока нет." else entries.joinToString("\\n\\n"))
            .setPositiveButton("Закрыть", null).show()
    }

    private fun toggleAgentMode() {
        val prefs = getSharedPreferences("werez_agent_settings", MODE_PRIVATE)
        val enabled = !prefs.getBoolean("enabled", false)
        if (enabled) {
            AlertDialog.Builder(this).setTitle("Включить автономного агента?")
                .setMessage("Агент сможет готовить задачи, но внешние действия и отправка данных должны подтверждаться отдельно. Фоновое выполнение пока не реализовано.")
                .setPositiveButton("Включить") { _, _ ->
                    prefs.edit().putBoolean("enabled", true).apply()
                    ActionJournal.record(this, "agent.mode", "Enabled; approval required")
                    findViewById<TextView>(R.id.agent_setup).text = "Автономный агент: включён"
                }.setNegativeButton("Отмена", null).show()
        } else {
            prefs.edit().putBoolean("enabled", false).apply()
            ActionJournal.record(this, "agent.mode", "Disabled")
            findViewById<TextView>(R.id.agent_setup).text = "Автономный агент: выключен"
        }
    }

    private fun toggleLongMemory() {
        val prefs = getSharedPreferences("werez_agent_settings", MODE_PRIVATE)
        val enabled = !prefs.getBoolean("long_memory", true)
        prefs.edit().putBoolean("long_memory", enabled).apply()
        ActionJournal.record(this, "memory.long_term", if (enabled) "Enabled" else "Disabled")
        refreshMemoryStatus()
        Toast.makeText(this, if (enabled) "Долговременная память включена" else "Долговременная память выключена", Toast.LENGTH_SHORT).show()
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

                val mmprojFile = File(modelFile.parentFile, MM_PROJ_FILE)
                if (!mmprojFile.isFile || mmprojFile.length() < MIN_MMPROJ_BYTES) {
                    mmprojFile.delete()
                    val tempMmproj = File(modelFile.parentFile, "$MM_PROJ_FILE.part")
                    tempMmproj.delete()
                    withContext(Dispatchers.Main) {
                        statusView.text = "Подготовка мультимодального проектора…"
                    }
                    assets.open(MM_PROJ_ASSET).buffered().use { input ->
                        FileOutputStream(tempMmproj).buffered().use { output ->
                            input.copyTo(output, 1024 * 1024)
                        }
                    }
                    if (tempMmproj.length() < MIN_MMPROJ_BYTES) {
                        tempMmproj.delete()
                        throw java.io.IOException("Мультимодальный проектор отсутствует или повреждён")
                    }
                    if (!tempMmproj.renameTo(mmprojFile)) {
                        tempMmproj.copyTo(mmprojFile, overwrite = true)
                        tempMmproj.delete()
                    }
                }
                multimodalProjector = mmprojFile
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
        val selectedFiles = pickedFiles.toList()
        if ((text.isEmpty() && selectedFiles.isEmpty()) || !modelReady) return
        inputView.setText("")
        val shown = if (selectedFiles.isEmpty()) text else text + "\n📎 " + selectedFiles.joinToString { queryDisplayName(it) }
        addMessage(shown, true)
        pickedFiles.clear()
        updateAttachmentPreviews()
        assistantBuffer.clear()
        sendButton.isEnabled = true
        sendButton.contentDescription = "Остановить ответ"

        generationJob = lifecycleScope.launch(Dispatchers.Default) {
            try {
                val activeEngine = engine ?: throw IllegalStateException("Движок не запущен")
                val imageUris = selectedFiles.filter { contentResolver.getType(it).orEmpty().startsWith("image/") }
                val textFiles = selectedFiles.filterNot { contentResolver.getType(it).orEmpty().startsWith("image/") }
                val attachmentContext = withContext(Dispatchers.IO) { buildAttachmentContext(textFiles) }
                val imageDescriptions = StringBuilder()

                if (imageUris.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        statusView.text = "Анализирую фото локальной vision-моделью…"
                        inputView.isEnabled = false
                    }
                    // Keep the main Qwen 2.5 7B model loaded while the separate vision model runs.
                    // Both models share device RAM; low-memory phones may still fail during image analysis.
                    withContext(Dispatchers.Main) {
                        statusView.text = "Первая загрузка Qwen-VL… это может занять время"
                    }
                    val visionModel = File(File(filesDir, "models"), MODEL_FILE)
                    val mmproj = multimodalProjector
                        ?: throw IllegalStateException("Мультимодальный проектор не загружен из APK")
                    imageUris.forEachIndexed { index, uri ->
                        val imageFile = withContext(Dispatchers.IO) { makeVisionImageFile(uri, index) }
                        try {
                            val description = withContext(Dispatchers.IO) {
                                VisionBridge.analyzeImage(
                                    visionModel.absolutePath,
                                    mmproj.absolutePath,
                                    imageFile.absolutePath,
                                    "Подробно опиши изображение по-русски: главные объекты, текст, действия и важные детали. Не выдумывай невидимые элементы."
                                )
                            }
                            imageDescriptions.append("\nФото ").append(index + 1).append(":\n")
                                .append(description).append("\n")
                        } finally {
                            imageFile.delete()
                        }
                    }
                    withContext(Dispatchers.Main) {
                        statusView.text = "Фото распознаны · Werez AI готова"
                    }
                }

                val memoryContext = withContext(Dispatchers.Main) { buildMemoryContext() }
                activeEngine.setSystemPrompt(SYSTEM_PROMPT + memoryContext)
                val prompt = listOf(
                    text,
                    attachmentContext,
                    if (imageDescriptions.isNotEmpty()) "РЕЗУЛЬТАТ АНАЛИЗА ПРИКРЕПЛЁННЫХ ФОТО:\n$imageDescriptions" else ""
                ).filter { it.isNotBlank() }.joinToString("\n\n")
                activeEngine.sendUserPrompt(prompt, 512).collect { token -> assistantBuffer.append(token) }
                val generated = assistantBuffer.toString().trim()
                val toolCall = AgentToolRouter.parse(generated)
                withContext(Dispatchers.Main) {
                    if (toolCall != null) {
                        addMessage("Подготовлено действие: ${AgentToolRouter.description(toolCall)}", false)
                        dispatchAgentToolCall(toolCall)
                    } else {
                        addMessage(generated.ifEmpty { "Ответ не получен." }, false)
                    }
                    refreshMemoryStatus()
                    statusView.text = "Werez AI готова · работает локально"
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    addMessage("Ошибка генерации: ${error.message ?: "неизвестная ошибка"}", false)
                    statusView.text = "Ошибка обработки запроса"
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

    private fun dispatchAgentToolCall(call: AgentToolCall) {
        val runAction = {
            lifecycleScope.launch {
                try {
                    val result = withContext(Dispatchers.IO) {
                        AgentToolRouter.execute(applicationContext, call)
                    }
                    ActionJournal.record(this@MainActivity, call.name, "tool execution", "success")
                    addMessage("Результат действия:\\n$result", false)
                } catch (error: Exception) {
                    ActionJournal.record(this@MainActivity, call.name, "tool execution", "failed")
                    addMessage("Не удалось выполнить действие: ${error.message ?: "ошибка"}", false)
                }
            }
        }
        if (AgentToolRouter.requiresConfirmation(call)) {
            AlertDialog.Builder(this)
                .setTitle("Подтверди действие")
                .setMessage(AgentToolRouter.description(call) + "\\n\\n" + AgentToolRouter.preview(call))
                .setPositiveButton("Выполнить") { _, _ ->
                    ActionJournal.record(this, call.name, "user approved", "approved")
                    runAction()
                }
                .setNegativeButton("Отмена") { _, _ ->
                    ActionJournal.record(this, call.name, "user declined", "cancelled")
                    addMessage("Действие отменено. Ничего не отправлено.", false)
                }
                .setCancelable(true)
                .show()
        } else {
            runAction()
        }
    }

    private fun ensureDownloadedModel(url: String, fileName: String, expectedBytes: Long, expectedSha256: String): File {
        val target = File(File(filesDir, "models"), fileName)
        target.parentFile?.mkdirs()

        fun hasValidFile(file: File): Boolean {
            if (!file.isFile || file.length() != expectedBytes) return false
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            return actual.equals(expectedSha256, ignoreCase = true)
        }

        if (hasValidFile(target)) return target
        target.delete()
        val temp = File(target.parentFile, fileName + ".part")
        temp.delete()
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            requestMethod = "GET"
        }
        try {
            connection.connect()
            if (connection.responseCode !in 200..299) {
                throw java.io.IOException("Сервер модели ответил: HTTP ${connection.responseCode}")
            }
            val serverLength = connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            if (serverLength > 0 && serverLength != expectedBytes) {
                throw java.io.IOException("Неверный размер файла модели: $fileName")
            }
            val digest = MessageDigest.getInstance("SHA-256")
            connection.inputStream.buffered().use { input ->
                FileOutputStream(temp).buffered().use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                    }
                }
            }
            if (temp.length() != expectedBytes) {
                throw java.io.IOException("Загрузка не завершена: неверный размер $fileName")
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(expectedSha256, ignoreCase = true)) {
                throw java.io.IOException("Контрольная сумма не совпала: $fileName")
            }
        } catch (error: Exception) {
            temp.delete()
            throw error
        } finally {
            connection.disconnect()
        }
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
        return target
    }

    private fun makeVisionImageFile(uri: Uri, index: Int): File {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            ?: throw java.io.IOException("Не удалось открыть выбранное фото")
        var sample = 1
        while (bounds.outWidth / sample > 1600 || bounds.outHeight / sample > 1600) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: throw java.io.IOException("Не удалось декодировать выбранное фото")
        val output = File(cacheDir, "werez-vision-$index.jpg")
        output.outputStream().buffered().use { stream ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, stream)) {
                bitmap.recycle()
                throw java.io.IOException("Не удалось подготовить фото для анализа")
            }
        }
        bitmap.recycle()
        return output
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

    private fun buildAttachmentContext(files: List<Uri>): String {
        if (files.isEmpty()) return ""
        return files.joinToString("\n") { uri ->
            val name = queryDisplayName(uri)
            val type = contentResolver.getType(uri).orEmpty()
            if (type.startsWith("text/") || type.contains("json") || type.contains("csv")) {
                val content = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText().take(20000) }.orEmpty()
                "Файл $name (содержимое):\n$content"
            } else {
                "Прикреплён файл $name ($type). Его содержимое не извлечено этой версией приложения."
            }
        }
    }

    private fun buildMemoryContext(): String {
        val recent = messages.takeLast(12).joinToString("\n") { (if (it.isUser) "Пользователь: " else "Werez AI: ") + it.content.take(700) }
        val memoryEnabled = getSharedPreferences("werez_agent_settings", MODE_PRIVATE)
            .getBoolean("long_memory", true)
        val saved = if (memoryEnabled) {
            getSharedPreferences(PREFS, MODE_PRIVATE).getString(LONG_MEMORY, "").orEmpty()
        } else {
            ""
        }
        val savedContext = if (saved.isBlank()) "" else
            "\n\nДОЛГОВРЕМЕННАЯ ПАМЯТЬ (используй как контекст, не выдумывай факты):\n$saved"
        return savedContext + "\n\nПОСЛЕДНИЕ СООБЩЕНИЯ ТЕКУЩЕГО ЧАТА:\n$recent"
    }

    private fun refreshMemoryStatus() {
        if (!::memoryView.isInitialized) return
        val enabled = getSharedPreferences("werez_agent_settings", MODE_PRIVATE)
            .getBoolean("long_memory", true)
        memoryView.text = if (enabled) {
            "Долговременная память включена. Сохраняются заметки из диалогов; в контекст добавляются последние 12 сообщений."
        } else {
            "Долговременная память выключена. Сохранённые заметки не передаются модели; последние 12 сообщений текущего чата остаются в контексте."
        }
    }

    private fun addMessage(text: String, isUser: Boolean) {
        messages.add(Message(UUID.randomUUID().toString(), text, isUser))
        adapter.notifyItemInserted(messages.lastIndex)
        messagesView.scrollToPosition(messages.lastIndex)
        saveMessages()
    }

    private fun startNewChat() {
        if (!modelReady || generationJob?.isActive == true) return
        saveMessages()
        activeChatId = UUID.randomUUID().toString()
        messages.clear()
        adapter.notifyDataSetChanged()
        addMessage("Новый чат. Чем могу помочь?", false)
        saveMessages()
        refreshChatList()
        chatListPanel.visibility = View.GONE
    }

    private fun toggleChatList() {
        if (chatListPanel.visibility == View.VISIBLE) {
            chatListPanel.visibility = View.GONE
        } else {
            refreshChatList()
            chatListPanel.visibility = View.VISIBLE
        }
    }

    private fun currentMessagesJson(): JSONArray {
        val array = JSONArray()
        messages.forEach { message ->
            array.put(JSONObject().put("id", message.id).put("content", message.content).put("user", message.isUser))
        }
        return array
    }

    private fun saveMessages() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val chats = try { JSONArray(prefs.getString(CHATS, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        val current = JSONObject()
        current.put("id", activeChatId.ifBlank { UUID.randomUUID().toString() })
        activeChatId = current.getString("id")
        current.put("messages", currentMessagesJson())
        val firstUser = messages.firstOrNull { it.isUser }?.content.orEmpty().trim()
        current.put("title", firstUser.replace("\n", " ").take(36).ifBlank { "Новый чат" })
        current.put("updated", System.currentTimeMillis())
        val updated = JSONArray()
        var found = false
        for (i in 0 until chats.length()) {
            val item = chats.optJSONObject(i) ?: continue
            if (item.optString("id") == activeChatId) {
                updated.put(current)
                found = true
            } else updated.put(item)
        }
        if (!found) updated.put(current)
        val sorted = (0 until updated.length()).mapNotNull { updated.optJSONObject(it) }
            .sortedByDescending { it.optLong("updated") }
        val limited = JSONArray()
        sorted.take(100).forEach { limited.put(it) }
        prefs.edit().putString(CHATS, limited.toString())
            .putString(ACTIVE_CHAT, activeChatId)
            .putString(LONG_MEMORY, messages.filter { it.isUser }.takeLast(30).joinToString("\n") { it.content.take(300) })
            .apply()
        if (::chatListItems.isInitialized) refreshChatList()
    }

    private fun restoreMessages() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val rawChats = prefs.getString(CHATS, null)
        if (!rawChats.isNullOrBlank()) {
            try {
                val chats = JSONArray(rawChats)
                activeChatId = prefs.getString(ACTIVE_CHAT, "").orEmpty()
                var selected: JSONObject? = null
                for (i in 0 until chats.length()) {
                    val item = chats.optJSONObject(i) ?: continue
                    if (item.optString("id") == activeChatId) selected = item
                }
                if (selected == null && chats.length() > 0) {
                    selected = chats.optJSONObject(0)
                    activeChatId = selected?.optString("id").orEmpty()
                }
                selected?.optJSONArray("messages")?.let { restoreMessageArray(it) }
                if (activeChatId.isNotBlank()) return
            } catch (_: Exception) { }
        }
        // Migrate the previous single-chat history format.
        val legacy = prefs.getString(HISTORY, "[]") ?: "[]"
        try {
            restoreMessageArray(JSONArray(legacy))
        } catch (_: Exception) { messages.clear() }
        activeChatId = UUID.randomUUID().toString()
        saveMessages()
    }

    private fun restoreMessageArray(array: JSONArray) {
        messages.clear()
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            messages.add(Message(
                item.optString("id", UUID.randomUUID().toString()),
                item.optString("content"),
                item.optBoolean("user")
            ))
        }
        adapter.notifyDataSetChanged()
        if (messages.isNotEmpty()) messagesView.scrollToPosition(messages.lastIndex)
    }

    private fun switchChat(chatId: String) {
        if (generationJob?.isActive == true || chatId == activeChatId) {
            chatListPanel.visibility = View.GONE
            return
        }
        saveMessages()
        val chats = try {
            JSONArray(getSharedPreferences(PREFS, MODE_PRIVATE).getString(CHATS, "[]") ?: "[]")
        } catch (_: Exception) { JSONArray() }
        for (i in 0 until chats.length()) {
            val item = chats.optJSONObject(i) ?: continue
            if (item.optString("id") == chatId) {
                activeChatId = chatId
                restoreMessageArray(item.optJSONArray("messages") ?: JSONArray())
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(ACTIVE_CHAT, chatId).apply()
                chatListPanel.visibility = View.GONE
                return
            }
        }
    }

    private fun refreshChatList() {
        if (!::chatListItems.isInitialized) return
        chatListItems.removeAllViews()
        val chats = try {
            JSONArray(getSharedPreferences(PREFS, MODE_PRIVATE).getString(CHATS, "[]") ?: "[]")
        } catch (_: Exception) { JSONArray() }
        for (i in 0 until chats.length()) {
            val item = chats.optJSONObject(i) ?: continue
            val id = item.optString("id")
            val title = item.optString("title", "Новый чат")
            val row = TextView(this).apply {
                text = (if (id == activeChatId) "●  " else "○  ") + title
                setTextColor(Color.WHITE)
                textSize = 14f
                setPadding(dp(14), dp(14), dp(14), dp(14))
                background = GradientDrawable().apply {
                    setColor(if (id == activeChatId) Color.argb(110, 30, 95, 170) else Color.argb(55, 255, 255, 255))
                    cornerRadius = dp(12).toFloat()
                }
                setOnClickListener { switchChat(id) }
            }
            chatListItems.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(7) })
        }
        if (chats.length() == 0) {
            val empty = TextView(this).apply {
                text = "Пока нет сохранённых чатов"
                setTextColor(Color.LTGRAY)
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }
            chatListItems.addView(empty)
        }
    }

    override fun onDestroy() {
        generationJob?.cancel()
        engine?.destroy()
        super.onDestroy()
    }

    companion object {
        private const val MODEL_FILE = "Qwen3-VL-2B-Instruct-abliterated-v1.Q4_K_M.gguf"
        private const val MODEL_ASSET = "models/Qwen3-VL-2B-Instruct-abliterated-v1.Q4_K_M.gguf"
        private const val MM_PROJ_FILE = "Qwen3-VL-2B-Instruct-abliterated-v1.mmproj-Q8_0.gguf"
        private const val MM_PROJ_ASSET = "models/Qwen3-VL-2B-Instruct-abliterated-v1.mmproj-Q8_0.gguf"
        private const val MIN_MODEL_BYTES = 1_000_000_000L
        private const val MIN_MMPROJ_BYTES = 400_000_000L
        private const val PREFS = "werez_ai_local"
        private const val HISTORY = "chat_history"
        private const val CHATS = "chats_v2"
        private const val ACTIVE_CHAT = "active_chat_id"
        private const val LONG_MEMORY = "long_memory"
        private const val SYSTEM_PROMPT =
            "Ты Werez AI — локальный русскоязычный ИИ-помощник. Отвечай ясно, полезно и по-русски. " +
            "Ты работаешь на Qwen3-VL-2B Abliterated. Если в сообщении есть результат анализа фотографий, используй его как визуальный контекст: " +
            "учитывай распознанные объекты, надписи, расположение, действия и детали. Отвечай на вопрос пользователя самостоятельно. " +
            "Если на фото что-то неразборчиво или результат анализа неуверенный, честно укажи это и не выдумывай детали. " +
            "Не утверждай, что выполняешь действия, если фактически их не выполнял. " +
            "Для инструментов используй только следующий протокол: если требуется реальное действие, верни JSON " +
            "{\"tool_call\":{\"name\":\"ИМЯ\",\"arguments\":{...}}} без Markdown и без пояснений. " +
            "Разрешённые инструменты: telegram.bot.getMe, telegram.bot.getUpdates, telegram.bot.getWebhookInfo, " +
            "telegram.bot.getMyCommands, telegram.bot.setMyCommands, telegram.bot.sendMessage, " +
            "github.getUser, github.listRepos, github.createIssue. " +
            "Аргументы sendMessage: chat_id и text. Аргументы setMyCommands: commands — массив объектов command и description. " +
            "Аргументы createIssue: repo (owner/name), title, body. " +
            "Не выдумывай chat_id, репозитории или данные аккаунта. Отправка сообщений и создание issue будут отдельно подтверждены пользователем. " +
            "Никогда не проси и не выводи токены, пароли или коды авторизации."
    }
}
