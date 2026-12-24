package com.example.llama

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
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
                if (initialState is InferenceEngine.State.Error) {
                    throw initialState.exception
                }

                val modelFile = File(File(filesDir, "models"), MODEL_FILE)
                modelFile.parentFile?.mkdirs()
                if (!modelFile.exists() || modelFile.length() < MIN_MODEL_BYTES) {
                    modelFile.delete()
                    withContext(Dispatchers.Main) {
                        statusView.text = "Установка встроенной модели… Это может занять несколько минут."
                    }
                    assets.open(MODEL_ASSET).buffered().use { source ->
                        FileOutputStream(modelFile).buffered().use { target ->
                            val buffer = ByteArray(1024 * 1024)
                            while (true) {
                                val count = source.read(buffer)
                                if (count < 0) break
                                target.write(buffer, 0, count)
                            }
                            target.flush()
                        }
                    }
                }

                withContext(Dispatchers.Main) {
                    statusView.text = "Загрузка нейросети в память…"
                }
                activeEngine.loadModel(modelFile.absolutePath)
                activeEngine.setSystemPrompt(SYSTEM_PROMPT)

                withContext(Dispatchers.Main) {
                    modelReady = true
                    statusView.text = "Werez AI готова · работает полностью локально"
                    inputView.isEnabled = true
                    inputView.hint = "Напишите сообщение…"
                    sendButton.isEnabled = true
                    sendButton.setImageResource(R.drawable.outline_send_24)
                    if (messages.isEmpty()) {
                        addMessage("Привет! Я Werez AI. Модель работает прямо на телефоне.", false)
                    }
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    statusView.text = "Не удалось запустить модель: ${error.message ?: "ошибка"}"
                    Toast.makeText(this@MainActivity, "Ошибка запуска Werez AI", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun sendMessage() {
        val text = inputView.text?.toString()?.trim().orEmpty()
        if (text.isEmpty() || !modelReady) return

        inputView.setText("")
        addMessage(text, true)
        assistantBuffer.clear()
        addMessage("", false)
        sendButton.isEnabled = true
        sendButton.contentDescription = "Остановить ответ"

        generationJob = lifecycleScope.launch(Dispatchers.Default) {
            try {
                engine?.sendUserPrompt(text, 768)?.collect { token ->
                    withContext(Dispatchers.Main) {
                        assistantBuffer.append(token)
                        val lastIndex = messages.lastIndex
                        if (lastIndex >= 0 && !messages[lastIndex].isUser) {
                            messages[lastIndex] = messages[lastIndex].copy(content = assistantBuffer.toString())
                            adapter.notifyItemChanged(lastIndex)
                            messagesView.scrollToPosition(lastIndex)
                            saveMessages()
                        }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    val lastIndex = messages.lastIndex
                    if (lastIndex >= 0 && !messages[lastIndex].isUser) {
                        messages[lastIndex] = messages[lastIndex].copy(
                            content = "Ошибка генерации: ${error.message ?: "неизвестная ошибка"}"
                        )
                        adapter.notifyItemChanged(lastIndex)
                        saveMessages()
                    }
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
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(HISTORY, array.toString()).apply()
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
        private const val MODEL_ASSET = "WerezAI-Qwen2.5-7B-Abliterated-v2-Q3_K_S.gguf"
        private const val MODEL_FILE = MODEL_ASSET
        private const val MIN_MODEL_BYTES = 3_000_000_000L
        private const val PREFS = "werez_ai_local"
        private const val HISTORY = "chat_history"
        private const val SYSTEM_PROMPT =
            "Ты Werez AI — локальный русскоязычный ИИ-помощник. Отвечай ясно, полезно и по-русски. " +
            "Не утверждай, что выполняешь действия, если фактически их не выполнял."
    }
}
