package app.ailocale

import android.content.Context
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Tools the AI can use to manage files, ONLY inside the AI folder. */
class FileTools(private val ctx: Context) {

    val folder: File
        get() {
            val pub = File(Environment.getExternalStorageDirectory(), "AI")
            val f = if (Environment.isExternalStorageManager()) pub
                    else File(ctx.getExternalFilesDir(null), "AI")
            f.mkdirs(); return f
        }

    private fun resolve(name: String): File {
        val f = File(folder, name).canonicalFile
        require(f.path.startsWith(folder.canonicalPath)) { "path outside the AI folder" }
        return f
    }

    fun run(name: String, argsJson: String): String = try {
        val a = if (argsJson.isBlank()) JSONObject() else JSONObject(argsJson)
        when (name) {
            "list_files" -> folder.walkTopDown().filter { it.isFile }
                .joinToString("\n") { it.relativeTo(folder).path }.ifEmpty { "(empty folder)" }
            "read_file" -> resolve(a.getString("name")).readText().take(20000)
            "write_file" -> resolve(a.getString("name")).let {
                it.parentFile?.mkdirs(); it.writeText(a.getString("content")); "saved ${a.getString("name")}"
            }
            "append_to_file" -> resolve(a.getString("name")).let {
                it.parentFile?.mkdirs(); it.appendText(a.getString("content") + "\n"); "appended to ${a.getString("name")}"
            }
            "delete_file" -> { resolve(a.getString("name")).delete(); "deleted ${a.getString("name")}" }
            else -> "unknown tool: $name"
        }
    } catch (e: Exception) { "error: ${e.message}" }

    val schema: JSONArray by lazy {
        fun tool(n: String, d: String, props: Map<String, String>, req: List<String>) = JSONObject()
            .put("type", "function")
            .put("function", JSONObject().put("name", n).put("description", d).put("parameters",
                JSONObject().put("type", "object")
                    .put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, JSONObject().put("type", "string").put("description", v)) } })
                    .put("required", JSONArray(req))))
        JSONArray()
            .put(tool("list_files", "List the files in the user's personal folder.", emptyMap(), emptyList()))
            .put(tool("read_file", "Read a file from the personal folder.", mapOf("name" to "file name, e.g. notes.md"), listOf("name")))
            .put(tool("write_file", "Create or overwrite a file in the personal folder.", mapOf("name" to "file name", "content" to "full text"), listOf("name", "content")))
            .put(tool("append_to_file", "Append text to the end of a file.", mapOf("name" to "file name", "content" to "text to append"), listOf("name", "content")))
            .put(tool("delete_file", "Delete a file.", mapOf("name" to "file name"), listOf("name")))
    }
}
