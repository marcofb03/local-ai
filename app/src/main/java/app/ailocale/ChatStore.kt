package app.ailocale

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ChatSummary(val id: String, val title: String, val updated: Long)

/** Saves every conversation as a JSON file in the app's private storage. */
class ChatStore(ctx: Context) {
    private val dir = File(ctx.filesDir, "chats").apply { mkdirs() }

    fun newId() = System.currentTimeMillis().toString()

    fun save(id: String, messages: List<Msg>, history: JSONArray) {
        if (messages.isEmpty()) return
        val title = messages.firstOrNull { it.role == "user" }?.text?.take(60) ?: "Conversation"
        val msgs = JSONArray()
        messages.forEach {
            msgs.put(JSONObject().put("role", it.role).put("text", it.text)
                .put("thinking", it.thinking).put("note", it.note))
        }
        val o = JSONObject().put("id", id).put("title", title)
            .put("updated", System.currentTimeMillis()).put("messages", msgs).put("history", history)
        val tmp = File(dir, "$id.json.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(File(dir, "$id.json"))
    }

    fun list(): List<ChatSummary> = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull {
        runCatching {
            val o = JSONObject(it.readText())
            ChatSummary(o.getString("id"), o.getString("title"), o.getLong("updated"))
        }.getOrNull()
    }.sortedByDescending { it.updated }

    fun load(id: String): Pair<List<Msg>, JSONArray>? = runCatching {
        val o = JSONObject(File(dir, "$id.json").readText())
        val arr = o.getJSONArray("messages")
        val msgs = (0 until arr.length()).map { i ->
            val m = arr.getJSONObject(i)
            Msg(m.getString("role"), m.optString("text"), m.optString("thinking"), m.optString("note"))
        }
        msgs to o.getJSONArray("history")
    }.getOrNull()

    fun delete(id: String) { File(dir, "$id.json").delete() }
}
