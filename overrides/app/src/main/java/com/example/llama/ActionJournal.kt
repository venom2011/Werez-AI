package com.example.llama

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Small local audit trail. Never write access tokens or message bodies here. */
object ActionJournal {
    private const val PREFS = "werez_action_journal"
    private const val KEY = "events"
    private const val LIMIT = 300

    @Synchronized
    fun record(context: Context, action: String, detail: String, outcome: String = "done") {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = try { JSONArray(prefs.getString(KEY, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        val next = JSONArray()
        val start = (current.length() - LIMIT + 1).coerceAtLeast(0)
        for (i in start until current.length()) current.optJSONObject(i)?.let { next.put(it) }
        next.put(JSONObject()
            .put("time", System.currentTimeMillis())
            .put("action", action.take(80))
            .put("detail", detail.take(180))
            .put("outcome", outcome.take(40)))
        prefs.edit().putString(KEY, next.toString()).apply()
    }

    fun read(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        val array = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        return (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.let {
                "${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it.optLong("time")))} · ${it.optString("action")} · ${it.optString("detail")} · ${it.optString("outcome")}"
            }
        }.reversed()
    }
}
