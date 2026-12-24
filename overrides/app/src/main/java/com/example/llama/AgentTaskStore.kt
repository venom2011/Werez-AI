package com.example.llama

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Persistent task queue for the local agent. Tasks are inert until explicitly approved and run. */
object AgentTaskStore {
    private const val PREFS = "werez_agent_tasks"
    private const val KEY = "queue"

    fun add(context: Context, title: String, instruction: String): String {
        val id = UUID.randomUUID().toString()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val tasks = try { JSONArray(prefs.getString(KEY, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        tasks.put(JSONObject().put("id", id).put("title", title.take(100))
            .put("instruction", instruction.take(4000)).put("state", "needs_approval")
            .put("created", System.currentTimeMillis()))
        prefs.edit().putString(KEY, tasks.toString()).apply()
        ActionJournal.record(context, "agent.task.created", title, "needs_approval")
        return id
    }

    fun list(context: Context): JSONArray {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        return try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
    }
}
