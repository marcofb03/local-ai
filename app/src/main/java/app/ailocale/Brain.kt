package app.ailocale

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Runs llama-server (llama.cpp) on the phone and talks to it over HTTP on 127.0.0.1. */
class Brain(private val ctx: Context) {
    private var proc: Process? = null
    var loadedModel: File? = null
        private set
    var loadedCtx = 0
        private set
    private val port = 8089
    private val base = "http://127.0.0.1:$port"
    val logFile = File(ctx.filesDir, "llama.log")

    @Volatile private var cancel = false

    companion object {
        /** RAM Android says is still available, in bytes. */
        fun availableRam(): Long = try {
            java.io.File("/proc/meminfo").readLines().first { it.startsWith("MemAvailable") }
                .filter { it.isDigit() }.toLong() * 1024
        } catch (_: Exception) { Long.MAX_VALUE }

        /** Rough RAM a model needs: the file + working memory (context cache, buffers). */
        fun neededRam(model: File, ctxSize: Int): Long = model.length() + ctxSize * 60_000L + 300_000_000L
    }

    fun start(model: File, threads: Int = 4, ctxSize: Int = 8192) {
        if (loadedModel == model && alive()) return
        stop()
        val bin = File(ctx.applicationInfo.nativeLibraryDir, "libllamaserver.so")
        val pb = ProcessBuilder(
            bin.absolutePath, "-m", model.absolutePath,
            "--host", "127.0.0.1", "--port", "$port",
            "-c", "$ctxSize", "-t", "$threads", "--jinja",
            "-ctk", "q8_0",
            "--reasoning-format", "deepseek",   // put any <think>…</think> into reasoning_content, not the answer          // compressed context cache: about half the memory
        ).redirectErrorStream(true).redirectOutput(logFile)
        pb.environment()["LD_LIBRARY_PATH"] = ctx.applicationInfo.nativeLibraryDir
        proc = pb.start()
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 180_000) {
            if (proc?.isAlive != true) error("The model failed to start:\n" + logTail())
            if (healthy()) { loadedModel = model; loadedCtx = ctxSize; return }
            Thread.sleep(500)
        }
        error("The model is taking too long to load")
    }

    fun stop() {
        proc?.destroy()
        proc?.waitFor()
        proc = null
        loadedModel = null
    }

    fun alive() = proc?.isAlive == true && healthy()

    private fun healthy(): Boolean = try {
        val c = URL("$base/health").openConnection() as HttpURLConnection
        c.connectTimeout = 1000; c.readTimeout = 1000
        val ok = c.responseCode == 200
        c.disconnect(); ok
    } catch (_: Exception) { false }

    fun logTail(): String = try { logFile.readLines().takeLast(15).joinToString("\n") } catch (_: Exception) { "" }

    fun cancel() { cancel = true }

    /** Splits raw model text into (answer, reasoning). Holds back a partial "<think" tag at the end. */
    private fun splitThinking(raw: String): Pair<String, String> {
        // models use different reasoning tags (<think>, <|think|>, </ifm|think> …): normalise them all
        val text = raw
            .replace(Regex("""</[a-z_|]*think\|?>"""), "</think>")
            .replace(Regex("""<\|?[a-z_|]*think\|?>"""), "<think>")
        val visible = StringBuilder(); val hidden = StringBuilder()
        var i = 0
        val orphanClose = text.indexOf("</think>")
        if (orphanClose >= 0 && text.lastIndexOf("<think>", orphanClose) < 0) {
            hidden.append(text, 0, orphanClose); i = orphanClose + 8
        }
        while (i < text.length) {
            val open = text.indexOf("<think>", i)
            if (open < 0) { visible.append(text, i, text.length); break }
            visible.append(text, i, open)
            val close = text.indexOf("</think>", open + 7)
            if (close < 0) { hidden.append(text, open + 7, text.length); i = text.length; break }
            hidden.append(text, open + 7, close); i = close + 8
        }
        var v = visible.toString()
            // small models sometimes print a tool call as plain text: never show or speak that
            .replace(Regex("(?s)<tool_call>.*?(</tool_call>|$)"), "")
        for (k in 6 downTo 1) if (v.endsWith("<think>".take(k))) { v = v.dropLast(k); break }
        return v.trimStart() to hidden.toString()
    }

    data class Reply(val content: String, val toolCalls: JSONArray, val stopped: Boolean)

    /**
     * One streaming call. onText receives answer chunks, onThinking receives reasoning chunks.
     */
    fun chat(
        messages: JSONArray,
        tools: JSONArray?,
        think: Boolean,
        onThinking: (String) -> Unit,
        onText: (String) -> Unit,
        onReset: (String) -> Unit = {},
    ): Reply {
        cancel = false
        val body = JSONObject()
            .put("messages", messages)
            .put("stream", true)
            .put("temperature", 0.7)
            .put("cache_prompt", true)
            .put("chat_template_kwargs", JSONObject().put("enable_thinking", think))
        if (tools != null && tools.length() > 0) body.put("tools", tools)

        val c = URL("$base/v1/chat/completions").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 5000
        c.readTimeout = 600_000
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        if (c.responseCode != 200) {
            val err = c.errorStream?.bufferedReader()?.readText() ?: ""
            error("Model error (${c.responseCode}): $err")
        }

        val content = StringBuilder()
        val raw = StringBuilder()
        var hiddenSent = 0
        val calls = sortedMapOf<Int, JSONObject>()
        var stopped = false
        c.inputStream.bufferedReader().use { r ->
            while (true) {
                if (cancel) { stopped = true; break }
                val line = r.readLine() ?: break
                if (!line.startsWith("data: ")) continue
                val data = line.removePrefix("data: ").trim()
                if (data == "[DONE]") break
                val choice = JSONObject(data).optJSONArray("choices")?.optJSONObject(0) ?: continue
                val delta = choice.optJSONObject("delta") ?: continue
                delta.optString("reasoning_content", "").takeIf { it.isNotEmpty() && it != "null" }?.let(onThinking)
                delta.optString("content", "").takeIf { it.isNotEmpty() && it != "null" }?.let { piece ->
                    // Some models (e.g. LFM3) still "think aloud" inside <think>…</think> even in fast mode:
                    // route that to the reasoning view and keep only the real answer.
                    raw.append(piece)
                    val (visible, hidden) = splitThinking(raw.toString())
                    if (hidden.length > hiddenSent) { onThinking(hidden.substring(hiddenSent)); hiddenSent = hidden.length }
                    if (visible.length > content.length && visible.startsWith(content)) {
                        val add = visible.substring(content.length); content.append(add); onText(add)
                    } else if (!visible.startsWith(content)) {
                        // what we showed turned out to be reasoning (a late </think>): take it back
                        content.setLength(0); content.append(visible); onReset(visible)
                    }
                }
                delta.optJSONArray("tool_calls")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val tc = arr.getJSONObject(i)
                        val idx = tc.optInt("index", i)
                        val acc = calls.getOrPut(idx) {
                            JSONObject().put("id", "").put("type", "function")
                                .put("function", JSONObject().put("name", "").put("arguments", ""))
                        }
                        tc.optString("id", "").takeIf { it.isNotEmpty() }?.let { acc.put("id", it) }
                        tc.optJSONObject("function")?.let { f ->
                            val af = acc.getJSONObject("function")
                            f.optString("name", "").takeIf { it.isNotEmpty() }?.let { af.put("name", af.getString("name") + it) }
                            f.optString("arguments", "").takeIf { it.isNotEmpty() }?.let { af.put("arguments", af.getString("arguments") + it) }
                        }
                    }
                }
            }
        }
        c.disconnect()
        val arr = JSONArray()
        calls.values.forEachIndexed { i, o -> if (o.getString("id").isEmpty()) o.put("id", "call_$i"); arr.put(o) }
        return Reply(content.toString(), arr, stopped)
    }
}
